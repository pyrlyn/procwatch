package procwatch

import kotlin.time.Duration
import kotlin.time.Instant

/**
 * One measurement of a process: what it is, how much CPU / memory / disk / network it uses,
 * and (optionally) the state of the whole machine at the same moment.
 *
 * Rates and percentages (for example [ProcessCpu.usagePercent] or [Counter.perSecond])
 * are averages over [elapsed] — the time between this measurement and the previous one.
 *
 * Instances are produced by [ProcWatch.watch], [ProcWatch.measure] and [ProcessMonitor.sample].
 *
 * @property timestamp wall-clock time when the measurement was taken.
 * @property elapsed length of the measurement window the rates were averaged over.
 * @property info identity and state of the process.
 * @property cpu CPU time and utilisation.
 * @property memory memory usage.
 * @property disk bytes read from / written to storage, or `null` when the OS denies access
 *   (Linux: `/proc/<pid>/io` of another user's process).
 * @property threadCount number of threads in the process.
 * @property threads per-thread details; `null` unless [MonitorOptions.collectThreads] is set.
 * @property openFileDescriptors number of open file descriptors (files, sockets, pipes…),
 *   or `null` when the OS denies access.
 * @property contextSwitches voluntary + involuntary context switches, or `null` when unavailable.
 * @property pageFaults page faults (minor + major), or `null` when unavailable.
 * @property network sockets and connections owned by the process; `null` when
 *   [MonitorOptions.collectConnections] is off or the OS denies access.
 * @property system state of the whole machine; `null` when [MonitorOptions.collectSystem] is off.
 */
public data class ProcessReport(
    val timestamp: Instant,
    val elapsed: Duration,
    val info: ProcessInfo,
    val cpu: ProcessCpu,
    val memory: ProcessMemory,
    val disk: ProcessDisk?,
    val threadCount: Int,
    val threads: List<ThreadReport>?,
    val openFileDescriptors: Int?,
    val contextSwitches: Counter?,
    val pageFaults: Counter?,
    val network: ProcessNetwork?,
    val system: SystemReport?,
) {
    /** Process identifier; shortcut for `info.pid`. */
    val pid: Int get() = info.pid

    /**
     * A compact single-line description, handy for logs:
     * `pid 4242 (java) RUNNING cpu 37.5% mem 512.0 MiB thr 48 fd 112 conn 7`.
     */
    public fun summary(): String = buildString {
        append("pid ").append(info.pid).append(" (").append(info.name).append(") ").append(info.state)
        append(" cpu ").append(cpu.usagePercent.formatFixed(1)).append('%')
        append(" mem ").append(formatBytes(memory.footprintBytes ?: memory.residentBytes))
        append(" thr ").append(threadCount)
        openFileDescriptors?.let { append(" fd ").append(it) }
        network?.let { append(" conn ").append(it.connections.size) }
        disk?.let {
            append(" io r/w ").append(formatBytes(it.read.perSecond.toLong())).append("/s ")
            append(formatBytes(it.written.perSecond.toLong())).append("/s")
        }
    }
}

/**
 * Identity and scheduling state of a process.
 *
 * @property pid process identifier.
 * @property parentPid identifier of the parent process.
 * @property name short process name (`comm` on Linux, `p_comm`/`p_name` on macOS).
 * @property executablePath absolute path of the executable, or `null` when the OS denies access.
 * @property arguments command line (`argv`), or `null` when the OS denies access.
 * @property userId real user id of the owner.
 * @property startTime wall-clock time the process was started.
 * @property state current scheduling state.
 */
public data class ProcessInfo(
    val pid: Int,
    val parentPid: Int,
    val name: String,
    val executablePath: String?,
    val arguments: List<String>?,
    val userId: Int,
    val startTime: Instant,
    val state: RunState,
)

/**
 * CPU usage of a process.
 *
 * Percentages follow the `top`/Activity Monitor convention: **100 % equals one fully busy
 * logical core**, so a process saturating 4 cores reports 400 %. Use [normalizedPercent]
 * for a value relative to the whole machine (0–100 %).
 *
 * @property userTime total CPU time spent in user mode since the process started.
 * @property systemTime total CPU time spent in the kernel on behalf of the process.
 * @property usagePercent CPU utilisation over the measurement window (user + system).
 * @property userPercent user-mode part of [usagePercent].
 * @property systemPercent kernel-mode part of [usagePercent].
 * @property normalizedPercent [usagePercent] divided by the number of logical cores (0–100 %).
 */
public data class ProcessCpu(
    val userTime: Duration,
    val systemTime: Duration,
    val usagePercent: Double,
    val userPercent: Double,
    val systemPercent: Double,
    val normalizedPercent: Double,
) {
    /** Total CPU time ([userTime] + [systemTime]). */
    val totalTime: Duration get() = userTime + systemTime
}

/**
 * Memory usage of a process.
 *
 * @property residentBytes resident set size (RSS): physical memory currently mapped by the process,
 *   including shared libraries.
 * @property virtualBytes size of the virtual address space.
 * @property footprintBytes macOS only: physical footprint — the number Activity Monitor shows in
 *   its *Memory* column (private dirty + compressed memory). `null` on Linux.
 * @property peakBytes peak memory usage over the process lifetime
 *   (macOS: peak physical footprint, Linux: peak RSS `VmHWM`), or `null` when unavailable.
 * @property swapBytes Linux only: amount of the process' memory swapped out (`VmSwap`).
 *   `null` on macOS, which compresses memory instead (counted in [footprintBytes]).
 * @property percentOfTotal [residentBytes] as a percentage of installed physical memory (like `ps %MEM`).
 */
public data class ProcessMemory(
    val residentBytes: Long,
    val virtualBytes: Long,
    val footprintBytes: Long?,
    val peakBytes: Long?,
    val swapBytes: Long?,
    val percentOfTotal: Double,
)

/**
 * Storage I/O of a process, in bytes that actually reached (or came from) the block layer —
 * page-cache hits are not counted.
 *
 * @property read bytes read from storage.
 * @property written bytes written to storage.
 */
public data class ProcessDisk(
    val read: Counter,
    val written: Counter,
)

/**
 * One thread of a monitored process. Only collected when [MonitorOptions.collectThreads] is set.
 *
 * @property id thread id (Linux TID, macOS 64-bit unique thread id).
 * @property name thread name, or `null` when the thread has none.
 * @property state current scheduling state.
 * @property userTime CPU time spent in user mode.
 * @property systemTime CPU time spent in the kernel.
 * @property usagePercent CPU utilisation of this thread over the window (100 % = one full core);
 *   0 when the previous sample had no thread list to compare with.
 * @property lastCpu Linux only: index of the logical core the thread last ran on; `null` on macOS.
 */
public data class ThreadReport(
    val id: Long,
    val name: String?,
    val state: RunState,
    val userTime: Duration,
    val systemTime: Duration,
    val usagePercent: Double,
    val lastCpu: Int?,
)

/** Scheduling state of a process or a thread. */
public enum class RunState {
    /** Running on a CPU or ready to run. */
    RUNNING,

    /** Waiting for an event (interruptible sleep). */
    SLEEPING,

    /** Waiting in the kernel and cannot be interrupted, usually on disk I/O (Linux `D`). */
    UNINTERRUPTIBLE,

    /** Stopped by a signal or a debugger. */
    STOPPED,

    /** Terminated but not yet reaped by its parent. */
    ZOMBIE,

    /** Idle kernel thread (Linux `I`) or a process still being created (macOS `SIDL`). */
    IDLE,

    /** Not recognised. */
    UNKNOWN,
}

/**
 * A cumulative counter together with its rate of change.
 *
 * @property total cumulative value since the counter started (process start or system boot).
 * @property perSecond average rate over the last measurement window, per second.
 */
public data class Counter(
    val total: Long,
    val perSecond: Double,
)
