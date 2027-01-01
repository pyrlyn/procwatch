package procwatch.internal

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.LongVar
import kotlinx.cinterop.MemScope
import kotlinx.cinterop.ULongVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.plus
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.set
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.toKString
import kotlinx.cinterop.toLong
import kotlinx.cinterop.value
import platform.darwin.CPU_STATE_IDLE
import platform.darwin.CPU_STATE_MAX
import platform.darwin.CPU_STATE_NICE
import platform.darwin.CPU_STATE_SYSTEM
import platform.darwin.CPU_STATE_USER
import platform.darwin.CTL_KERN
import platform.darwin.CTL_NET
import platform.darwin.HOST_VM_INFO64
import platform.darwin.KERN_PROCARGS2
import platform.darwin.KERN_SUCCESS
import platform.darwin.PROCESSOR_CPU_LOAD_INFO
import platform.darwin.host_processor_info
import platform.darwin.host_statistics64
import platform.darwin.integer_tVar
import platform.darwin.mach_host_self
import platform.darwin.mach_msg_type_number_tVar
import platform.darwin.mach_task_self_
import platform.darwin.natural_tVar
import platform.darwin.processor_info_array_tVar
import platform.darwin.sysctl
import platform.darwin.sysctlbyname
import platform.darwin.vm_deallocate
import platform.darwin.vm_kernel_page_size
import platform.darwin.vm_statistics64
import platform.darwin.xsw_usage
import platform.osx.INI_IPV6
import platform.osx.PROC_PIDFDSOCKETINFO
import platform.osx.PROC_PIDLISTFDS
import platform.osx.PROC_PIDLISTTHREADS
import platform.osx.PROC_PIDTASKINFO
import platform.osx.PROC_PIDTBSDINFO
import platform.osx.PROC_PIDTHREADID64INFO
import platform.osx.PROC_PIDTHREADINFO
import platform.osx.PROC_PIDT_SHORTBSDINFO
import platform.osx.PROX_FDTYPE_SOCKET
import platform.osx.SOCKINFO_IN
import platform.osx.SOCKINFO_TCP
import platform.osx.in_sockinfo
import platform.osx.proc_bsdinfo
import platform.osx.proc_bsdshortinfo
import platform.osx.proc_fdinfo
import platform.osx.proc_pid_rusage
import platform.osx.proc_pidfdinfo
import platform.osx.proc_pidinfo
import platform.osx.proc_pidpath
import platform.osx.proc_taskinfo
import platform.osx.proc_threadinfo
import platform.osx.socket_fdinfo
import platform.osx.statfs
import platform.posix.AF_INET
import platform.posix.AF_INET6
import platform.posix.EACCES
import platform.posix.EPERM
import platform.posix.ESRCH
import platform.posix.IFF_LOOPBACK
import platform.posix.IFF_UP
import platform.posix.IF_NAMESIZE
import platform.posix.IPPROTO_UDP
import platform.posix.NET_RT_IFLIST2
import platform.posix.PF_ROUTE
import platform.posix.RTM_IFINFO2
import platform.posix.RUSAGE_INFO_V4
import platform.posix.errno
import platform.posix.if_indextoname
import platform.posix.if_msghdr
import platform.posix.if_msghdr2
import platform.posix.rusage_info_v4
import platform.posix.size_tVar
import platform.posix.timeval
import procwatch.AddressFamily
import procwatch.DiskSpace
import procwatch.ProcWatchException
import procwatch.ProcessAccessDeniedException
import procwatch.ProcessNetwork
import procwatch.ProcessNotFoundException
import procwatch.RunState
import procwatch.SocketConnection
import procwatch.SwapUsage
import procwatch.SystemInfo
import procwatch.SystemMemory
import procwatch.TcpState
import procwatch.TransportProtocol
import procwatch.internal.mach.mach_timebase_info
import procwatch.internal.mach.mach_timebase_info_data_t
import kotlin.time.Clock
import kotlin.time.Instant

internal actual fun platformProbe(): PlatformProbe = DarwinProbe()

// <sys/proc.h> process states (p_stat).
private const val SIDL = 1u
private const val SSTOP = 4u
private const val SZOMB = 5u

/** Lists unique 64-bit thread ids. Defined in the private `proc_info_private.h`; stable since macOS 10.15. */
private const val PROC_PIDLISTTHREADIDS = 28

/** `PROC_PIDPATHINFO_MAXSIZE` = 4 * MAXPATHLEN. */
private const val PATH_BUFFER_SIZE = 4096

/**
 * macOS backend built on public, unprivileged APIs: `libproc` (`proc_pidinfo`, `proc_pid_rusage`,
 * `proc_pidfdinfo`), Mach host statistics and `sysctl`. No `task_for_pid`, so no entitlements are needed.
 * Processes of other users require root (the kernel answers `EPERM`).
 */
internal class DarwinProbe : PlatformProbe {
    private val host = mach_host_self()
    private val timebaseNumer: Long
    private val timebaseDenom: Long

    init {
        memScoped {
            val timebase = alloc<mach_timebase_info_data_t>()
            mach_timebase_info(timebase.ptr)
            timebaseNumer = timebase.numer.toLong().coerceAtLeast(1)
            timebaseDenom = timebase.denom.toLong().coerceAtLeast(1)
        }
    }

    private val logicalCpus: Int by lazy { sysctlLong("hw.logicalcpu")?.toInt()?.coerceAtLeast(1) ?: 1 }
    private val totalMemory: Long by lazy { sysctlLong("hw.memsize") ?: 0L }
    private val pageSize: Long = vm_kernel_page_size.toLong()
    private val bootTime: Instant by lazy {
        memScoped {
            val tv = alloc<timeval>()
            val size = alloc<size_tVar>().apply { value = sizeOf<timeval>().convert() }
            if (sysctlbyname("kern.boottime", tv.ptr, size.ptr, null, 0u) != 0) return@memScoped Instant.DISTANT_PAST
            Instant.fromEpochMilliseconds(tv.tv_sec * 1000 + tv.tv_usec / 1000)
        }
    }

    override fun currentPid(): Int = posixCurrentPid()

    override fun logicalCpuCount(): Int = logicalCpus

    override fun totalMemoryBytes(): Long = totalMemory

    override fun isAlive(pid: Int): Boolean {
        if (!posixProcessExists(pid)) return false
        return memScoped {
            val info = alloc<proc_bsdshortinfo>()
            val size = sizeOf<proc_bsdshortinfo>().toInt()
            // `kill` succeeds for a zombie, and only a non-zero argument makes this call find one as well.
            if (proc_pidinfo(pid, PROC_PIDT_SHORTBSDINFO, 1u, info.ptr, size) == size) info.pbsi_status != SZOMB
            else errno != ESRCH
        }
    }

    override fun systemInfo(): SystemInfo {
        val uname = posixUname()
        return SystemInfo(
            osName = "macOS",
            osVersion = sysctlString("kern.osproductversion") ?: "",
            kernelVersion = uname.release,
            architecture = uname.machine,
            hostname = uname.nodename,
            cpuModel = sysctlString("machdep.cpu.brand_string"),
            logicalCores = logicalCpus,
            physicalCores = sysctlLong("hw.physicalcpu")?.toInt(),
            totalMemoryBytes = totalMemory,
            pageSize = pageSize,
            bootTime = bootTime,
        )
    }

    override fun diskSpace(path: String): DiskSpace = memScoped {
        val fs = alloc<statfs>()
        if (statfs(path, fs.ptr) != 0) throw ProcWatchException("statfs($path) failed: ${errorText(errno)}")
        val block = fs.f_bsize.toLong()
        DiskSpace(path, fs.f_blocks.toLong() * block, fs.f_bfree.toLong() * block, fs.f_bavail.toLong() * block)
    }

    // ---------------------------------------------------------------- process

    override fun readProcess(
        pid: Int,
        includeStatic: Boolean,
        includeThreads: Boolean,
        includeConnections: Boolean,
    ): RawProcess = memScoped {
        val bsd = alloc<proc_bsdinfo>()
        val bsdSize = sizeOf<proc_bsdinfo>().toInt()
        if (proc_pidinfo(pid, PROC_PIDTBSDINFO, 0u, bsd.ptr, bsdSize) != bsdSize) {
            throw failure(pid, errno, "proc_pidinfo(PROC_PIDTBSDINFO)")
        }
        if (bsd.pbi_status == SZOMB) throw ProcessNotFoundException(pid)

        val task = alloc<proc_taskinfo>()
        val taskSize = sizeOf<proc_taskinfo>().toInt()
        if (proc_pidinfo(pid, PROC_PIDTASKINFO, 0u, task.ptr, taskSize) != taskSize) {
            throw failure(pid, errno, "proc_pidinfo(PROC_PIDTASKINFO)")
        }

        val usage = alloc<rusage_info_v4>()
        val hasUsage = proc_pid_rusage(pid, RUSAGE_INFO_V4, usage.ptr.reinterpret()) == 0

        val fds = listFds(pid)
        val state = when (bsd.pbi_status) {
            SSTOP -> RunState.STOPPED
            SIDL -> RunState.IDLE
            else -> if (task.pti_numrunning > 0) RunState.RUNNING else RunState.SLEEPING
        }

        RawProcess(
            pid = pid,
            parentPid = bsd.pbi_ppid.toInt(),
            name = bsd.pbi_name.toKString().ifEmpty { bsd.pbi_comm.toKString() },
            userId = bsd.pbi_uid.toInt(),
            startTimeMillis = bsd.pbi_start_tvsec.toLong() * 1000 + bsd.pbi_start_tvusec.toLong() / 1000,
            state = state,
            // Task times are in Mach absolute-time units (1 tick = 41.67 ns on Apple silicon).
            userNanos = machToNanos(task.pti_total_user.toLong()),
            systemNanos = machToNanos(task.pti_total_system.toLong()),
            residentBytes = task.pti_resident_size.toLong(),
            virtualBytes = task.pti_virtual_size.toLong(),
            footprintBytes = if (hasUsage) usage.ri_phys_footprint.toLong() else null,
            peakBytes = if (hasUsage) usage.ri_lifetime_max_phys_footprint.toLong() else null,
            swapBytes = null,
            diskReadBytes = if (hasUsage) usage.ri_diskio_bytesread.toLong() else null,
            diskWrittenBytes = if (hasUsage) usage.ri_diskio_byteswritten.toLong() else null,
            threadCount = task.pti_threadnum,
            contextSwitches = task.pti_csw.toUInt().toLong(),
            pageFaults = task.pti_faults.toUInt().toLong(),
            openFileDescriptors = fds?.size,
            executablePath = if (includeStatic) executablePath(pid) else null,
            arguments = if (includeStatic) arguments(pid) else null,
            threads = if (includeThreads) threads(pid, task.pti_threadnum) else null,
            network = if (includeConnections && fds != null) network(pid, fds) else null,
        )
    }

    private fun failure(pid: Int, code: Int, call: String): ProcWatchException = when (code) {
        ESRCH -> ProcessNotFoundException(pid)
        EPERM, EACCES -> ProcessAccessDeniedException(pid, "$call: ${errorText(code)}")
        else -> ProcWatchException("$call failed for pid $pid: ${errorText(code)}")
    }

    private fun machToNanos(ticks: Long): Long =
        if (timebaseNumer == timebaseDenom) ticks
        else ticks / timebaseDenom * timebaseNumer + ticks % timebaseDenom * timebaseNumer / timebaseDenom

    private class Fd(val fd: Int, val type: UInt)

    /** Open descriptors, or `null` when the kernel refuses to list them. */
    private fun listFds(pid: Int): List<Fd>? = memScoped {
        val needed = proc_pidinfo(pid, PROC_PIDLISTFDS, 0u, null, 0)
        if (needed < 0) return null
        val entrySize = sizeOf<proc_fdinfo>().toInt()
        // Leave room for descriptors opened between the two calls.
        val capacity = needed / entrySize + 32
        val buffer = allocArray<proc_fdinfo>(capacity)
        val got = proc_pidinfo(pid, PROC_PIDLISTFDS, 0u, buffer, capacity * entrySize)
        if (got < 0 || (got == 0 && needed > 0)) return null
        List(got / entrySize) { Fd(buffer[it].proc_fd, buffer[it].proc_fdtype) }
    }

    private fun network(pid: Int, fds: List<Fd>): ProcessNetwork = memScoped {
        val sockets = fds.filter { it.type == PROX_FDTYPE_SOCKET.toUInt() }
        val info = alloc<socket_fdinfo>()
        val size = sizeOf<socket_fdinfo>().toInt()
        val connections = sockets.mapNotNull { fd ->
            if (proc_pidfdinfo(pid, fd.fd, PROC_PIDFDSOCKETINFO, info.ptr, size) != size) return@mapNotNull null
            val psi = info.psi
            if (psi.soi_family != AF_INET && psi.soi_family != AF_INET6) return@mapNotNull null
            when (psi.soi_kind.toUInt()) {
                SOCKINFO_TCP -> connection(
                    TransportProtocol.TCP,
                    psi.soi_proto.pri_tcp.tcpsi_ini,
                    tcpState(psi.soi_proto.pri_tcp.tcpsi_state),
                )
                SOCKINFO_IN ->
                    if (psi.soi_protocol == IPPROTO_UDP) connection(TransportProtocol.UDP, psi.soi_proto.pri_in, null) else null
                else -> null
            }
        }
        ProcessNetwork(socketCount = sockets.size, connections = connections)
    }

    private fun connection(protocol: TransportProtocol, ini: in_sockinfo, state: TcpState?): SocketConnection {
        // An AF_INET6 socket talking to an IPv4 peer stores v4 addresses; INI_IPV6 tells them apart.
        val v6 = (ini.insi_vflag.toInt() and INI_IPV6) != 0
        val localPort = networkToHostShort(ini.insi_lport)
        val remotePort = networkToHostShort(ini.insi_fport)
        val connected = remotePort != 0
        return SocketConnection(
            protocol = protocol,
            family = if (v6) AddressFamily.IPV6 else AddressFamily.IPV4,
            localAddress = address(ini.insi_laddr.ptr.reinterpret(), v6),
            localPort = localPort,
            remoteAddress = if (connected) address(ini.insi_faddr.ptr.reinterpret(), v6) else null,
            remotePort = if (connected) remotePort else null,
            state = state,
        )
    }

    /** `insi_laddr` / `insi_faddr` union: in6_addr, or in4in6_addr whose IPv4 address sits at offset 12. */
    private fun address(union: CPointer<ByteVar>, v6: Boolean): String =
        if (v6) formatIp(union.readBytes(16)) else formatIp((union + 12)!!.readBytes(4))

    /** Ports are stored in network byte order; both macOS targets are little-endian. */
    private fun networkToHostShort(value: Int): Int = ((value and 0xFF) shl 8) or ((value shr 8) and 0xFF)

    /** `TSI_S_*` constants from `<sys/proc_info.h>`. */
    private fun tcpState(code: Int): TcpState = when (code) {
        0 -> TcpState.CLOSED
        1 -> TcpState.LISTEN
        2 -> TcpState.SYN_SENT
        3 -> TcpState.SYN_RECEIVED
        4 -> TcpState.ESTABLISHED
        5 -> TcpState.CLOSE_WAIT
        6 -> TcpState.FIN_WAIT_1
        7 -> TcpState.CLOSING
        8 -> TcpState.LAST_ACK
        9 -> TcpState.FIN_WAIT_2
        10 -> TcpState.TIME_WAIT
        else -> TcpState.UNKNOWN
    }

    private fun threads(pid: Int, hint: Int): List<RawThread>? = memScoped {
        val capacity = hint.coerceAtLeast(1) + 64
        val ids = allocArray<ULongVar>(capacity)
        val bytes = capacity * sizeOf<ULongVar>().toInt()
        // Prefer unique thread ids (match pthread_threadid_np); fall back to pthread handles.
        var infoFlavor = PROC_PIDTHREADID64INFO
        var listed = proc_pidinfo(pid, PROC_PIDLISTTHREADIDS, 0u, ids, bytes)
        if (listed <= 0) {
            infoFlavor = PROC_PIDTHREADINFO
            listed = proc_pidinfo(pid, PROC_PIDLISTTHREADS, 0u, ids, bytes)
        }
        if (listed <= 0) return null
        val info = alloc<proc_threadinfo>()
        val infoSize = sizeOf<proc_threadinfo>().toInt()
        (0 until listed / sizeOf<ULongVar>().toInt()).mapNotNull { i ->
            val id = ids[i]
            if (proc_pidinfo(pid, infoFlavor, id, info.ptr, infoSize) != infoSize) return@mapNotNull null
            RawThread(
                id = id.toLong(),
                name = info.pth_name.toKString().ifEmpty { null },
                state = threadState(info.pth_run_state),
                // Thread times are already in nanoseconds.
                userNanos = info.pth_user_time.toLong(),
                systemNanos = info.pth_system_time.toLong(),
                lastCpu = null,
            )
        }
    }

    /** `TH_STATE_*` constants from `<mach/thread_info.h>`. */
    private fun threadState(code: Int): RunState = when (code) {
        1 -> RunState.RUNNING
        2, 5 -> RunState.STOPPED
        3 -> RunState.SLEEPING
        4 -> RunState.UNINTERRUPTIBLE
        else -> RunState.UNKNOWN
    }

    private fun executablePath(pid: Int): String? = memScoped {
        val buffer = allocArray<ByteVar>(PATH_BUFFER_SIZE)
        if (proc_pidpath(pid, buffer, PATH_BUFFER_SIZE.toUInt()) <= 0) null else buffer.toKString()
    }

    /**
     * `KERN_PROCARGS2` layout: `int argc`, executable path, NUL padding, then `argc` NUL-terminated
     * arguments followed by the environment (which is ignored).
     */
    private fun arguments(pid: Int): List<String>? = memScoped {
        val argMax = sysctlLong("kern.argmax")?.toInt() ?: return null
        val mib = allocArray<IntVar>(3)
        mib[0] = CTL_KERN
        mib[1] = KERN_PROCARGS2
        mib[2] = pid
        val buffer = allocArray<ByteVar>(argMax)
        val size = alloc<size_tVar>().apply { value = argMax.convert() }
        if (sysctl(mib, 3u, buffer, size.ptr, null, 0u) != 0) return null
        val length = size.value.toInt()
        if (length < 4) return null
        val argc = buffer.reinterpret<IntVar>()[0]
        val bytes = buffer.readBytes(length)
        var pos = 4
        while (pos < length && bytes[pos] != 0.toByte()) pos++
        while (pos < length && bytes[pos] == 0.toByte()) pos++
        val args = ArrayList<String>(argc.coerceIn(0, 1024))
        while (args.size < argc && pos < length) {
            val start = pos
            while (pos < length && bytes[pos] != 0.toByte()) pos++
            args += bytes.decodeToString(start, pos)
            pos++
        }
        args
    }

    // ----------------------------------------------------------------- system

    override fun readSystem(): RawSystem = RawSystem(
        coreTicks = cpuTicks(),
        hasIoWait = false,
        tickCounterBits = 32,
        memory = memory(),
        loadAverage = posixLoadAverage(),
        interfaces = interfaces(),
        uptime = Clock.System.now() - bootTime,
    )

    private fun cpuTicks(): List<CpuTicks> = memScoped {
        val cpuCount = alloc<natural_tVar>()
        val info = alloc<processor_info_array_tVar>()
        val infoCount = alloc<mach_msg_type_number_tVar>()
        if (host_processor_info(host, PROCESSOR_CPU_LOAD_INFO, cpuCount.ptr, info.ptr, infoCount.ptr) != KERN_SUCCESS) {
            return emptyList()
        }
        val array = info.value ?: return emptyList()
        try {
            List(cpuCount.value.toInt()) { cpu ->
                fun ticks(state: Int) = array[cpu * CPU_STATE_MAX + state].toUInt().toLong()
                CpuTicks(
                    user = ticks(CPU_STATE_USER),
                    nice = ticks(CPU_STATE_NICE),
                    system = ticks(CPU_STATE_SYSTEM),
                    idle = ticks(CPU_STATE_IDLE),
                )
            }
        } finally {
            // The kernel allocated the array in our address space.
            vm_deallocate(
                mach_task_self_,
                array.toLong().convert(),
                (infoCount.value.toLong() * sizeOf<integer_tVar>()).convert(),
            )
        }
    }

    /** Same definitions as Activity Monitor: used = app memory + wired + compressed. */
    private fun memory(): SystemMemory = memScoped {
        val swap = swap()
        val stats = alloc<vm_statistics64>()
        val count = alloc<mach_msg_type_number_tVar>().apply {
            value = (sizeOf<vm_statistics64>() / sizeOf<integer_tVar>()).convert()
        }
        if (host_statistics64(host, HOST_VM_INFO64, stats.ptr.reinterpret(), count.ptr) != KERN_SUCCESS) {
            return SystemMemory(totalMemory, 0, 0, 0, swap)
        }
        val appPages = stats.internal_page_count.toLong() - stats.purgeable_count.toLong()
        val usedPages = appPages + stats.wire_count.toLong() + stats.compressor_page_count.toLong()
        val freePages = (stats.free_count.toLong() - stats.speculative_count.toLong()).coerceAtLeast(0)
        val cachedPages = stats.external_page_count.toLong() + stats.purgeable_count.toLong()
        SystemMemory(
            totalBytes = totalMemory,
            availableBytes = (totalMemory - usedPages * pageSize).coerceAtLeast(0),
            freeBytes = freePages * pageSize,
            cachedBytes = cachedPages * pageSize,
            swap = swap,
        )
    }

    private fun MemScope.swap(): SwapUsage {
        val usage = alloc<xsw_usage>()
        val size = alloc<size_tVar>().apply { value = sizeOf<xsw_usage>().convert() }
        if (sysctlbyname("vm.swapusage", usage.ptr, size.ptr, null, 0u) != 0) return SwapUsage(0, 0)
        return SwapUsage(usage.xsu_total.toLong(), usage.xsu_used.toLong())
    }

    /** Interface counters via `NET_RT_IFLIST2`, which (unlike getifaddrs) has 64-bit counters. */
    private fun interfaces(): List<RawInterface> = memScoped {
        val mib = allocArray<IntVar>(6)
        mib[0] = CTL_NET
        mib[1] = PF_ROUTE
        mib[2] = 0
        mib[3] = 0
        mib[4] = NET_RT_IFLIST2
        mib[5] = 0
        val size = alloc<size_tVar>()
        if (sysctl(mib, 6u, null, size.ptr, null, 0u) != 0) return emptyList()
        // Interfaces may appear between the two calls.
        val capacity = size.value.toLong() + 4096
        val buffer = allocArray<ByteVar>(capacity)
        size.value = capacity.convert()
        if (sysctl(mib, 6u, buffer, size.ptr, null, 0u) != 0) return emptyList()
        val end = size.value.toLong()
        val nameBuffer = allocArray<ByteVar>(IF_NAMESIZE)
        val result = ArrayList<RawInterface>()
        var offset = 0L
        while (offset + sizeOf<if_msghdr>() <= end) {
            val message = (buffer + offset)!!
            val header = message.reinterpret<if_msghdr>().pointed
            val length = header.ifm_msglen.toLong()
            if (length <= 0) break
            if (header.ifm_type.toInt() == RTM_IFINFO2) {
                val m = message.reinterpret<if_msghdr2>().pointed
                val data = m.ifm_data
                val index = m.ifm_index.toUInt()
                result += RawInterface(
                    name = if_indextoname(index, nameBuffer)?.toKString() ?: "if$index",
                    isUp = (m.ifm_flags and IFF_UP) != 0,
                    isLoopback = (m.ifm_flags and IFF_LOOPBACK) != 0,
                    rxBytes = data.ifi_ibytes.toLong(),
                    txBytes = data.ifi_obytes.toLong(),
                    rxPackets = data.ifi_ipackets.toLong(),
                    txPackets = data.ifi_opackets.toLong(),
                    rxErrors = data.ifi_ierrors.toLong(),
                    txErrors = data.ifi_oerrors.toLong(),
                )
            }
            offset += length
        }
        result
    }

    // ----------------------------------------------------------------- sysctl

    private fun sysctlLong(name: String): Long? = memScoped {
        val value = alloc<LongVar>().apply { this.value = 0 }
        val size = alloc<size_tVar>().apply { this.value = sizeOf<LongVar>().convert() }
        if (sysctlbyname(name, value.ptr, size.ptr, null, 0u) != 0) return null
        // 4-byte integers land in the low half of the zeroed little-endian buffer.
        value.value
    }

    private fun sysctlString(name: String): String? = memScoped {
        val size = alloc<size_tVar>()
        if (sysctlbyname(name, null, size.ptr, null, 0u) != 0 || size.value == 0uL) return null
        val buffer = allocArray<ByteVar>(size.value.toLong() + 1)
        if (sysctlbyname(name, buffer, size.ptr, null, 0u) != 0) return null
        buffer[size.value.toLong()] = 0
        buffer.toKString().trim()
    }
}
