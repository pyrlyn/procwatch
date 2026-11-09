package procwatch

import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * What to collect about a process and how often.
 *
 * ```
 * val options = MonitorOptions(interval = 500.milliseconds, collectThreads = true)
 * ProcWatch.watch(pid, options).collect { println(it.summary()) }
 * ```
 *
 * @property interval time between two reports in [ProcWatch.watch], and the measurement window
 *   of [ProcWatch.measure]. Shorter intervals give noisier percentages; 250 ms–2 s is a good range.
 * @property collectThreads fill [ProcessReport.threads] with per-thread CPU usage.
 *   Costs one extra system call (macOS) or file read (Linux) per thread.
 * @property collectConnections fill [ProcessReport.network] with the process' TCP/UDP sockets.
 *   Costs one call per socket on macOS and a scan of `/proc/<pid>/fd` plus the socket tables on Linux.
 * @property collectSystem fill [ProcessReport.system] with machine-wide CPU, memory and network figures.
 */
public data class MonitorOptions(
    val interval: Duration = 1.seconds,
    val collectThreads: Boolean = false,
    val collectConnections: Boolean = true,
    val collectSystem: Boolean = true,
) {
    init {
        require(interval.isPositive() && interval.isFinite()) { "interval must be positive and finite, was $interval" }
    }
}
