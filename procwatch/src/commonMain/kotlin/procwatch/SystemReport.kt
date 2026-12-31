package procwatch

import kotlin.time.Duration
import kotlin.time.Instant

/**
 * One measurement of the whole machine: CPU load per core, free memory, swap, load average
 * and network throughput per interface.
 *
 * Percentages and rates are averages over [elapsed].
 *
 * @property timestamp wall-clock time when the measurement was taken.
 * @property elapsed length of the measurement window.
 * @property cpu CPU utilisation, total and per logical core.
 * @property memory physical memory and swap.
 * @property loadAverage run-queue load average.
 * @property network traffic per network interface.
 * @property uptime time since boot.
 */
public data class SystemReport(
    val timestamp: Instant,
    val elapsed: Duration,
    val cpu: SystemCpu,
    val memory: SystemMemory,
    val loadAverage: LoadAverage,
    val network: SystemNetwork,
    val uptime: Duration,
)

/**
 * Machine-wide CPU utilisation. All values are percentages of the machine's capacity (0–100 %).
 *
 * @property usagePercent busy time (everything except idle and I/O wait).
 * @property userPercent time running user code (including `nice`d processes).
 * @property systemPercent time running kernel code (including interrupt handling).
 * @property idlePercent idle time, including [ioWaitPercent]. `usagePercent + idlePercent == 100`.
 * @property ioWaitPercent Linux only: idle time with outstanding disk I/O; `null` on macOS.
 * @property cores the same breakdown for each logical core.
 */
public data class SystemCpu(
    val usagePercent: Double,
    val userPercent: Double,
    val systemPercent: Double,
    val idlePercent: Double,
    val ioWaitPercent: Double?,
    val cores: List<CoreUsage>,
)

/**
 * Utilisation of a single logical CPU core (0–100 %).
 *
 * @property index core index, as numbered by the OS (`cpu0`, `cpu1`…). Linux reports online cores
 *   only, so the numbers can have gaps; a core that just came online shows 0 % for one sample.
 */
public data class CoreUsage(
    val index: Int,
    val usagePercent: Double,
    val userPercent: Double,
    val systemPercent: Double,
    val idlePercent: Double,
)

/**
 * Physical memory of the machine.
 *
 * @property totalBytes installed physical memory.
 * @property availableBytes memory that can be given to applications without swapping:
 *   Linux `MemAvailable`; on macOS `total − (app memory + wired + compressed)`, which matches
 *   Activity Monitor's *Memory Used*.
 * @property freeBytes completely unused memory. Usually small — the OS uses spare memory as
 *   cache; look at [availableBytes] to judge memory pressure.
 * @property cachedBytes file cache that can be reclaimed (Linux `Buffers + Cached + SReclaimable`,
 *   macOS *Cached Files*).
 * @property swap swap space.
 */
public data class SystemMemory(
    val totalBytes: Long,
    val availableBytes: Long,
    val freeBytes: Long,
    val cachedBytes: Long,
    val swap: SwapUsage,
) {
    /** Memory in use: [totalBytes] − [availableBytes]. */
    val usedBytes: Long get() = (totalBytes - availableBytes).coerceAtLeast(0)

    /** [usedBytes] as a percentage of [totalBytes]. */
    val usagePercent: Double get() = percentOf(usedBytes, totalBytes)
}

/**
 * Swap space.
 *
 * @property totalBytes size of all swap areas (on macOS it grows and shrinks dynamically).
 * @property usedBytes swap in use.
 */
public data class SwapUsage(
    val totalBytes: Long,
    val usedBytes: Long,
) {
    /** Unused swap. */
    val freeBytes: Long get() = (totalBytes - usedBytes).coerceAtLeast(0)
}

/**
 * Average number of runnable (and, on Linux, uninterruptible) tasks.
 * Compare it with [SystemInfo.logicalCores]: a load above the core count means CPU contention.
 */
public data class LoadAverage(
    val oneMinute: Double,
    val fiveMinutes: Double,
    val fifteenMinutes: Double,
)

/**
 * Network traffic of the machine.
 *
 * @property interfaces every network interface reported by the OS, including loopback and down ones.
 */
public data class SystemNetwork(
    val interfaces: List<NetworkInterfaceReport>,
) {
    /** Bytes received by all interfaces that are up, excluding loopback. */
    val received: Counter get() = sum { it.received }

    /** Bytes sent by all interfaces that are up, excluding loopback. */
    val sent: Counter get() = sum { it.sent }

    /** Looks an interface up by name (`en0`, `eth0`, `lo`…). */
    public operator fun get(name: String): NetworkInterfaceReport? = interfaces.firstOrNull { it.name == name }

    private inline fun sum(selector: (NetworkInterfaceReport) -> Counter): Counter {
        var total = 0L
        var perSecond = 0.0
        for (iface in interfaces) {
            if (!iface.isUp || iface.isLoopback) continue
            val counter = selector(iface)
            total += counter.total
            perSecond += counter.perSecond
        }
        return Counter(total, perSecond)
    }
}

/**
 * Traffic of a single network interface.
 *
 * @property name interface name (`en0`, `eth0`, `lo`, `utun3`…).
 * @property isUp whether the interface is administratively up.
 * @property isLoopback whether this is a loopback interface.
 * @property received bytes received.
 * @property sent bytes sent.
 * @property packetsReceived packets received.
 * @property packetsSent packets sent.
 * @property receiveErrors receive errors since boot.
 * @property sendErrors transmit errors since boot.
 */
public data class NetworkInterfaceReport(
    val name: String,
    val isUp: Boolean,
    val isLoopback: Boolean,
    val received: Counter,
    val sent: Counter,
    val packetsReceived: Counter,
    val packetsSent: Counter,
    val receiveErrors: Long,
    val sendErrors: Long,
)

/**
 * Static facts about the machine, see [ProcWatch.systemInfo].
 *
 * @property osName `macOS` or `Linux`.
 * @property osVersion product version (`15.1`) on macOS, distribution name (`Ubuntu 24.04.1 LTS`) on Linux.
 * @property kernelVersion kernel release (`uname -r`).
 * @property architecture machine architecture (`arm64`, `x86_64`, `aarch64`).
 * @property hostname network host name.
 * @property cpuModel CPU brand string, or `null` when the OS does not report one.
 * @property logicalCores number of online logical CPUs (hardware threads).
 * @property physicalCores number of physical cores, or `null` when the OS does not report it.
 * @property totalMemoryBytes installed physical memory.
 * @property pageSize memory page size in bytes.
 * @property bootTime wall-clock time of the last boot.
 */
public data class SystemInfo(
    val osName: String,
    val osVersion: String,
    val kernelVersion: String,
    val architecture: String,
    val hostname: String,
    val cpuModel: String?,
    val logicalCores: Int,
    val physicalCores: Int?,
    val totalMemoryBytes: Long,
    val pageSize: Long,
    val bootTime: Instant,
)

/**
 * Capacity of the file system that contains a path, see [ProcWatch.diskSpace].
 *
 * @property path the path that was queried.
 * @property totalBytes size of the file system.
 * @property freeBytes free space, including blocks reserved for the super-user.
 * @property availableBytes free space available to unprivileged users.
 */
public data class DiskSpace(
    val path: String,
    val totalBytes: Long,
    val freeBytes: Long,
    val availableBytes: Long,
) {
    /** Space in use: [totalBytes] − [freeBytes]. */
    val usedBytes: Long get() = (totalBytes - freeBytes).coerceAtLeast(0)

    /** [usedBytes] as a percentage of [totalBytes]. */
    val usagePercent: Double get() = percentOf(usedBytes, totalBytes)
}

internal fun percentOf(part: Long, whole: Long): Double =
    if (whole <= 0) 0.0 else part.toDouble() * 100.0 / whole.toDouble()
