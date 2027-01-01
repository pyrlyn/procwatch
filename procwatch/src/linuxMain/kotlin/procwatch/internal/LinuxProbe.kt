package procwatch.internal

import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import platform.linux.statvfs
import platform.posix.EACCES
import platform.posix.ENOENT
import platform.posix.EPERM
import platform.posix.ESRCH
import platform.posix._SC_CLK_TCK
import platform.posix._SC_NPROCESSORS_ONLN
import platform.posix._SC_PAGESIZE
import platform.posix.errno
import platform.posix.sysconf
import procwatch.AddressFamily
import procwatch.DiskSpace
import procwatch.ProcWatchException
import procwatch.ProcessAccessDeniedException
import procwatch.ProcessNetwork
import procwatch.ProcessNotFoundException
import procwatch.SocketConnection
import procwatch.SwapUsage
import procwatch.SystemInfo
import procwatch.SystemMemory
import procwatch.TransportProtocol
import kotlin.experimental.ExperimentalNativeApi
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

internal actual fun platformProbe(): PlatformProbe = LinuxProbe()

private const val IFF_UP = 0x1L
private const val IFF_LOOPBACK = 0x8L

/** Socket tables of the process' network namespace. */
private val SOCKET_TABLES = listOf(
    Triple("tcp", TransportProtocol.TCP, AddressFamily.IPV4),
    Triple("tcp6", TransportProtocol.TCP, AddressFamily.IPV6),
    Triple("udp", TransportProtocol.UDP, AddressFamily.IPV4),
    Triple("udp6", TransportProtocol.UDP, AddressFamily.IPV6),
)

/**
 * Linux backend reading procfs and sysfs. Works unprivileged; for processes of other users
 * the kernel hides `/proc/<pid>/{io,fd,exe}`, so disk I/O, descriptors, connections and the
 * executable path become `null` while CPU and memory stay available.
 */
internal class LinuxProbe : PlatformProbe {
    private val clockTicks: Long = sysconf(_SC_CLK_TCK).takeIf { it > 0 } ?: 100L
    private val pageSize: Long = sysconf(_SC_PAGESIZE).takeIf { it > 0 } ?: 4096L

    @OptIn(ExperimentalNativeApi::class)
    private val littleEndian: Boolean = Platform.isLittleEndian

    private val bootTimeSeconds: Long by lazy {
        readTextOrNull("/proc/stat")?.let { ProcFs.parseCpuStat(it).bootTimeSeconds } ?: 0L
    }
    private val totalMemory: Long by lazy {
        readTextOrNull("/proc/meminfo")?.let { ProcFs.bytes(ProcFs.parseKeyValues(it), "MemTotal") } ?: 0L
    }

    override fun currentPid(): Int = posixCurrentPid()

    override fun logicalCpuCount(): Int = sysconf(_SC_NPROCESSORS_ONLN).toInt().coerceAtLeast(1)

    override fun totalMemoryBytes(): Long = totalMemory

    override fun isAlive(pid: Int): Boolean {
        if (!posixProcessExists(pid)) return false
        val stat = readTextOrNull("/proc/$pid/stat") ?: return true
        return runCatching { ProcFs.parseStat(stat).state !in "ZXx" }.getOrDefault(true)
    }

    override fun systemInfo(): SystemInfo {
        val uname = posixUname()
        val osRelease = readTextOrNull("/etc/os-release")?.let(ProcFs::parseOsRelease).orEmpty()
        val cpuInfo = readTextOrNull("/proc/cpuinfo").orEmpty()
        return SystemInfo(
            osName = "Linux",
            osVersion = osRelease["PRETTY_NAME"] ?: osRelease["NAME"] ?: "",
            kernelVersion = uname.release,
            architecture = uname.machine,
            hostname = uname.nodename,
            cpuModel = ProcFs.cpuModel(cpuInfo),
            logicalCores = logicalCpuCount(),
            physicalCores = ProcFs.physicalCores(cpuInfo),
            totalMemoryBytes = totalMemory,
            pageSize = pageSize,
            bootTime = Instant.fromEpochSeconds(bootTimeSeconds),
        )
    }

    override fun diskSpace(path: String): DiskSpace = memScoped {
        val fs = alloc<statvfs>()
        if (statvfs(path, fs.ptr) != 0) throw ProcWatchException("statvfs($path) failed: ${errorText(errno)}")
        val block = fs.f_frsize.toLong()
        DiskSpace(path, fs.f_blocks.toLong() * block, fs.f_bfree.toLong() * block, fs.f_bavail.toLong() * block)
    }

    // ---------------------------------------------------------------- process

    override fun readProcess(
        pid: Int,
        includeStatic: Boolean,
        includeThreads: Boolean,
        includeConnections: Boolean,
    ): RawProcess {
        val base = "/proc/$pid"
        val stat = try {
            ProcFs.parseStat(readText("$base/stat"))
        } catch (e: PosixException) {
            throw e.toProcessError(pid)
        }
        if (stat.state in "ZXx") throw ProcessNotFoundException(pid)

        val status = readTextOrNull("$base/status")?.let(ProcFs::parseKeyValues).orEmpty()
        val io = readTextOrNull("$base/io")?.let(ProcFs::parseKeyValues)
        val fds = try {
            listDir("$base/fd")
        } catch (_: PosixException) {
            null
        }
        val voluntary = ProcFs.firstNumber(status, "voluntary_ctxt_switches")
        val involuntary = ProcFs.firstNumber(status, "nonvoluntary_ctxt_switches")

        return RawProcess(
            pid = pid,
            parentPid = stat.parentPid,
            name = stat.name,
            userId = ProcFs.firstNumber(status, "Uid")?.toInt() ?: -1,
            startTimeMillis = bootTimeSeconds * 1000 + stat.startTicks * 1000 / clockTicks,
            state = ProcFs.runState(stat.state),
            userNanos = ticksToNanos(stat.userTicks),
            systemNanos = ticksToNanos(stat.systemTicks),
            residentBytes = stat.residentPages * pageSize,
            virtualBytes = stat.virtualBytes,
            footprintBytes = null,
            peakBytes = ProcFs.bytes(status, "VmHWM"),
            swapBytes = ProcFs.bytes(status, "VmSwap"),
            diskReadBytes = io?.let { ProcFs.bytes(it, "read_bytes") },
            diskWrittenBytes = io?.let { ProcFs.bytes(it, "write_bytes") },
            threadCount = stat.threadCount,
            contextSwitches = if (voluntary != null && involuntary != null) voluntary + involuntary else null,
            pageFaults = stat.minorFaults + stat.majorFaults,
            openFileDescriptors = fds?.size,
            executablePath = if (includeStatic) readLink("$base/exe") else null,
            arguments = if (includeStatic) readTextOrNull("$base/cmdline")?.let(ProcFs::parseCmdline) else null,
            threads = if (includeThreads) threads(base) else null,
            network = if (includeConnections && fds != null) network(base, fds) else null,
        )
    }

    private fun PosixException.toProcessError(pid: Int): ProcWatchException = when (code) {
        ENOENT, ESRCH -> ProcessNotFoundException(pid)
        EACCES, EPERM -> ProcessAccessDeniedException(pid, "$path: ${errorText(code)}")
        else -> ProcWatchException(message ?: "read failed", this)
    }

    private fun ticksToNanos(ticks: Long): Long =
        if (1_000_000_000L % clockTicks == 0L) ticks * (1_000_000_000L / clockTicks)
        else (ticks.toDouble() * 1e9 / clockTicks).toLong()

    private fun threads(base: String): List<RawThread>? {
        val ids = try {
            listDir("$base/task")
        } catch (_: PosixException) {
            return null
        }
        return ids.mapNotNull { tid ->
            // Threads may exit while we iterate.
            val text = readTextOrNull("$base/task/$tid/stat") ?: return@mapNotNull null
            val stat = runCatching { ProcFs.parseStat(text) }.getOrNull() ?: return@mapNotNull null
            RawThread(
                id = tid.toLongOrNull() ?: return@mapNotNull null,
                name = stat.name.ifEmpty { null },
                state = ProcFs.runState(stat.state),
                userNanos = ticksToNanos(stat.userTicks),
                systemNanos = ticksToNanos(stat.systemTicks),
                lastCpu = stat.processor,
            )
        }.sortedBy { it.id }
    }

    /** Socket inodes from `/proc/<pid>/fd/N -> socket:[inode]`, matched against the socket tables. */
    private fun network(base: String, fds: List<String>): ProcessNetwork {
        val inodes = HashSet<Long>()
        for (fd in fds) {
            val target = readLink("$base/fd/$fd") ?: continue
            if (target.startsWith("socket:[") && target.endsWith("]")) {
                target.substring(8, target.length - 1).toLongOrNull()?.let(inodes::add)
            }
        }
        if (inodes.isEmpty()) return ProcessNetwork(0, emptyList())
        val connections = ArrayList<SocketConnection>()
        for ((file, protocol, family) in SOCKET_TABLES) {
            val table = readTextOrNull("$base/net/$file") ?: continue
            connections += ProcFs.parseSockets(table, protocol, family, inodes, littleEndian)
        }
        return ProcessNetwork(socketCount = inodes.size, connections = connections)
    }

    // ----------------------------------------------------------------- system

    override fun readSystem(): RawSystem {
        val cpu = ProcFs.parseCpuStat(readText("/proc/stat"))
        val meminfo = ProcFs.parseKeyValues(readText("/proc/meminfo"))
        fun mem(key: String) = ProcFs.bytes(meminfo, key) ?: 0L
        val free = mem("MemFree")
        val swapTotal = mem("SwapTotal")
        val memory = SystemMemory(
            totalBytes = mem("MemTotal"),
            // MemAvailable exists since Linux 3.14; older kernels get the classic estimate.
            availableBytes = ProcFs.bytes(meminfo, "MemAvailable") ?: (free + mem("Buffers") + mem("Cached")),
            freeBytes = free,
            cachedBytes = mem("Buffers") + mem("Cached") + mem("SReclaimable"),
            swap = SwapUsage(swapTotal, (swapTotal - mem("SwapFree")).coerceAtLeast(0)),
        )
        val interfaces = ProcFs.parseNetDev(readTextOrNull("/proc/net/dev").orEmpty()).map { row ->
            val flags = readTextOrNull("/sys/class/net/${row.name}/flags")?.trim()?.removePrefix("0x")?.toLongOrNull(16)
            RawInterface(
                name = row.name,
                isUp = flags?.let { it and IFF_UP != 0L } ?: true,
                isLoopback = flags?.let { it and IFF_LOOPBACK != 0L } ?: (row.name == "lo"),
                rxBytes = row.rxBytes,
                txBytes = row.txBytes,
                rxPackets = row.rxPackets,
                txPackets = row.txPackets,
                rxErrors = row.rxErrors,
                txErrors = row.txErrors,
            )
        }
        val uptime = readTextOrNull("/proc/uptime")?.substringBefore(' ')?.toDoubleOrNull()?.seconds ?: Duration.ZERO
        return RawSystem(
            coreTicks = cpu.cores,
            coreIds = cpu.coreIds,
            hasIoWait = true,
            tickCounterBits = 64,
            memory = memory,
            loadAverage = posixLoadAverage(),
            interfaces = interfaces,
            uptime = uptime,
        )
    }
}
