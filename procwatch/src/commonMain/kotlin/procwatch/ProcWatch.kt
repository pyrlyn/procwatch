package procwatch

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import procwatch.internal.PlatformProbe
import procwatch.internal.ProcessSampler
import procwatch.internal.SystemSampler
import procwatch.internal.platformProbe
import procwatch.internal.pollingFlow
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Entry point of the library: real-time monitoring of a process by its PID.
 *
 * Three styles are available, pick whichever fits your code:
 *
 * **Stream** — a [Flow] that emits a [ProcessReport] every [MonitorOptions.interval] and
 * completes when the process exits:
 * ```
 * ProcWatch.watch(pid).collect { r ->
 *     println("cpu ${r.cpu.usagePercent}%  rss ${formatBytes(r.memory.residentBytes)}")
 * }
 * ```
 *
 * **One-shot** — measure once over a short window:
 * ```
 * val report = ProcWatch.measure(pid, MonitorOptions(interval = 500.milliseconds))
 * ```
 *
 * **Pull** — call [ProcessMonitor.sample] whenever you need fresh numbers (metrics scrapers,
 * game loops, existing schedulers):
 * ```
 * val monitor = ProcWatch.monitor(pid)
 * while (running) { export(monitor.sample()); sleep(...) }
 * ```
 *
 * The same three styles exist for machine-wide figures: [watchSystem], [measureSystem],
 * [systemMonitor]. Static facts are available from [systemInfo] and [diskSpace].
 *
 * All functions are safe to call from any thread. Sampling performs blocking system calls,
 * so the suspending variants run it on [Dispatchers.IO].
 *
 * Supported platforms: macOS (arm64, x64) and Linux (x64, arm64).
 */
public object ProcWatch {
    private val probe: PlatformProbe by lazy { platformProbe() }

    /** PID of the current process. */
    public val currentPid: Int get() = probe.currentPid()

    /**
     * Returns `true` if a process with this PID exists and is not a zombie.
     * Processes of other users count as alive even when they cannot be inspected.
     */
    public fun isAlive(pid: Int): Boolean = probe.isAlive(pid)

    /** Static information about the machine: OS, CPU model, core count, installed memory. */
    public fun systemInfo(): SystemInfo = probe.systemInfo()

    /**
     * Size and free space of the file system that contains [path].
     *
     * @throws ProcWatchException if the path does not exist or cannot be accessed.
     */
    public fun diskSpace(path: String = "/"): DiskSpace = probe.diskSpace(path)

    /**
     * Streams reports about process [pid], one every [MonitorOptions.interval].
     *
     * The flow is cold: each collector gets its own independent measurements. The first report
     * arrives after one interval (rates need two samples). The flow **completes normally when
     * the process exits** (or its PID is reused by a new process).
     *
     * Reports are paced against a monotonic clock; if the collector is slower than the interval,
     * missed ticks are skipped rather than queued, so every report is fresh.
     *
     * @throws ProcessNotFoundException (when collected) if the process does not exist.
     * @throws ProcessAccessDeniedException (when collected) if the OS refuses access to it.
     */
    public fun watch(pid: Int, options: MonitorOptions = MonitorOptions()): Flow<ProcessReport> {
        requireValidPid(pid)
        return pollingFlow(options.interval) { ProcessSampler(pid, options, probe) }
    }

    /**
     * Measures process [pid] once: takes a sample, waits [MonitorOptions.interval],
     * takes another and returns the report for that window.
     *
     * @throws ProcessNotFoundException if the process does not exist or exits while measuring.
     * @throws ProcessAccessDeniedException if the OS refuses access to it.
     */
    public suspend fun measure(pid: Int, options: MonitorOptions = MonitorOptions()): ProcessReport {
        requireValidPid(pid)
        val sampler = withContext(Dispatchers.IO) { ProcessSampler(pid, options, probe) }
        delay(options.interval)
        return withContext(Dispatchers.IO) { sampler.next() } ?: throw ProcessNotFoundException(pid)
    }

    /**
     * Creates a pull-style monitor for process [pid]. Each [ProcessMonitor.sample] call returns
     * figures averaged since the previous call (or since creation, for the first one).
     *
     * @throws ProcessNotFoundException if the process does not exist.
     * @throws ProcessAccessDeniedException if the OS refuses access to it.
     */
    public fun monitor(pid: Int, options: MonitorOptions = MonitorOptions()): ProcessMonitor {
        requireValidPid(pid)
        return ProcessMonitor(ProcessSampler(pid, options, probe))
    }

    /**
     * Streams machine-wide reports, one every [interval]. The flow never completes on its own;
     * cancel the collecting coroutine to stop it.
     */
    public fun watchSystem(interval: Duration = 1.seconds): Flow<SystemReport> {
        requireValidInterval(interval)
        return pollingFlow(interval) { SystemSampler(probe) }
    }

    /** Measures the machine once over a [window]. */
    public suspend fun measureSystem(window: Duration = 1.seconds): SystemReport {
        requireValidInterval(window)
        val sampler = withContext(Dispatchers.IO) { SystemSampler(probe) }
        delay(window)
        return withContext(Dispatchers.IO) { sampler.next() }
    }

    /** Creates a pull-style monitor of machine-wide figures, see [SystemMonitor.sample]. */
    public fun systemMonitor(): SystemMonitor = SystemMonitor(SystemSampler(probe))

    private fun requireValidPid(pid: Int) = require(pid > 0) { "pid must be positive, was $pid" }

    private fun requireValidInterval(interval: Duration) =
        require(interval.isPositive() && interval.isFinite()) { "interval must be positive and finite, was $interval" }
}

/**
 * Pull-style process monitor created by [ProcWatch.monitor].
 *
 * Every [sample] call returns a report whose rates are averaged over the time since the
 * previous call. Not thread-safe: call [sample] from one thread at a time.
 */
public class ProcessMonitor internal constructor(private val sampler: ProcessSampler) {
    /** PID of the monitored process. */
    public val pid: Int get() = sampler.pid

    /** Options this monitor was created with. */
    public val options: MonitorOptions get() = sampler.options

    /**
     * Takes a measurement. Performs blocking system calls (typically well under a millisecond).
     *
     * @throws ProcessNotFoundException if the process has exited.
     * @throws ProcessAccessDeniedException if the OS refuses access to it.
     */
    public fun sample(): ProcessReport = sampler.next() ?: throw ProcessNotFoundException(pid)
}

/**
 * Pull-style machine monitor created by [ProcWatch.systemMonitor].
 * Not thread-safe: call [sample] from one thread at a time.
 */
public class SystemMonitor internal constructor(private val sampler: SystemSampler) {
    /** Takes a measurement averaged over the time since the previous call (or creation). */
    public fun sample(): SystemReport = sampler.next()
}
