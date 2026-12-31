package procwatch.internal

import procwatch.DiskSpace
import procwatch.LoadAverage
import procwatch.ProcessNetwork
import procwatch.RunState
import procwatch.SystemInfo
import procwatch.SystemMemory
import kotlin.time.Duration

/**
 * Platform backend. Returns raw cumulative counters; [ProcessSampler] and [SystemSampler]
 * turn pairs of raw samples into rates and percentages.
 */
internal interface PlatformProbe {
    fun currentPid(): Int
    fun isAlive(pid: Int): Boolean
    fun systemInfo(): SystemInfo
    fun diskSpace(path: String): DiskSpace
    fun logicalCpuCount(): Int
    fun totalMemoryBytes(): Long

    /**
     * @param includeStatic read rarely-changing data (executable path, arguments).
     * @throws procwatch.ProcessNotFoundException if the process is gone or a zombie.
     * @throws procwatch.ProcessAccessDeniedException if the core counters are not readable.
     */
    fun readProcess(pid: Int, includeStatic: Boolean, includeThreads: Boolean, includeConnections: Boolean): RawProcess

    fun readSystem(): RawSystem
}

internal expect fun platformProbe(): PlatformProbe

internal class RawProcess(
    val pid: Int,
    val parentPid: Int,
    val name: String,
    val userId: Int,
    /** Start time in epoch milliseconds; also used to detect PID reuse. */
    val startTimeMillis: Long,
    val state: RunState,
    val userNanos: Long,
    val systemNanos: Long,
    val residentBytes: Long,
    val virtualBytes: Long,
    val footprintBytes: Long?,
    val peakBytes: Long?,
    val swapBytes: Long?,
    val diskReadBytes: Long?,
    val diskWrittenBytes: Long?,
    val threadCount: Int,
    val contextSwitches: Long?,
    val pageFaults: Long?,
    val openFileDescriptors: Int?,
    val executablePath: String?,
    val arguments: List<String>?,
    val threads: List<RawThread>?,
    val network: ProcessNetwork?,
)

internal class RawThread(
    val id: Long,
    val name: String?,
    val state: RunState,
    val userNanos: Long,
    val systemNanos: Long,
    val lastCpu: Int?,
)

/** Cumulative CPU time of one core (or of all cores together) in OS-specific ticks. */
internal class CpuTicks(
    val user: Long,
    val nice: Long,
    val system: Long,
    val idle: Long,
    val ioWait: Long = 0,
    val irq: Long = 0,
    val softIrq: Long = 0,
    val steal: Long = 0,
)

internal class RawInterface(
    val name: String,
    val isUp: Boolean,
    val isLoopback: Boolean,
    val rxBytes: Long,
    val txBytes: Long,
    val rxPackets: Long,
    val txPackets: Long,
    val rxErrors: Long,
    val txErrors: Long,
)

internal class RawSystem(
    /** One entry per online logical core; the machine total is the sum of per-core deltas. */
    val coreTicks: List<CpuTicks>,
    /** Whether [CpuTicks.ioWait] is meaningful on this platform. */
    val hasIoWait: Boolean,
    /** Width of the tick counters: macOS reports 32-bit counters that wrap around. */
    val tickCounterBits: Int,
    val memory: SystemMemory,
    val loadAverage: LoadAverage,
    val interfaces: List<RawInterface>,
    val uptime: Duration,
    /**
     * OS number of the core at the same position of [coreTicks]. Linux leaves offline cores out, so
     * there the numbers may have gaps and change between samples.
     */
    val coreIds: List<Int> = coreTicks.indices.toList(),
)
