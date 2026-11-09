# Module procwatch

Real-time resource monitoring of a single process (by PID) and of the whole machine, for
Kotlin/Native on macOS and Linux.

The entry point is [procwatch.ProcWatch]. There are three ways to use it:

```kotlin
// 1. A stream of reports: the flow completes when the process exits.
ProcWatch.watch(pid, MonitorOptions(interval = 1.seconds)).collect { report ->
    println(report.summary())
}

// 2. One report measured over a window.
val report = ProcWatch.measure(pid)

// 3. Pull-style, for your own loop or scheduler.
val monitor = ProcWatch.monitor(pid)
// ... later, as often as needed:
val next = monitor.sample()
```

Every [procwatch.ProcessReport] carries CPU (relative to one core and normalized to the
machine), memory, disk I/O, threads, file descriptors, context switches, page faults, socket
connections and, optionally, a [procwatch.SystemReport] with per-core load, memory, swap,
load average and per-interface network throughput.

Rates (percentages, bytes per second) are computed from the difference between two
consecutive samples, which is why the first report arrives one interval after the start.

Fields that the operating system refuses to report for the current user (for example disk
I/O of another user's process on Linux) are `null` instead of failing the whole report.

# Package procwatch

Public API: [procwatch.ProcWatch], report types, options, exceptions and formatting helpers.
