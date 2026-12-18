---
title: Usage
tags:
  - procwatch
  - guide
---

# Usage

## Add the dependency

The coordinates are `io.github.pyrlyn:procwatch`. The [README](../README.md) states that the
first release, `0.1.0-rc.2`, is not on Maven Central yet. `./gradlew :procwatch:publishToMavenLocal`
installs the same coordinates into the local Maven repository (see [[Build]]).

```kotlin
// build.gradle.kts of a Kotlin Multiplatform project
repositories { mavenCentral() }

kotlin {
    sourceSets.nativeMain.dependencies {
        implementation("io.github.pyrlyn:procwatch:0.1.0-rc.2")
    }
}
```

## Entry points

Everything starts from the object `ProcWatch` in the package `procwatch`.

| Function | Returns | Use |
| --- | --- | --- |
| `watch(pid, options)` | `Flow<ProcessReport>` | One report per interval. Completes when the process exits or its PID is reused. |
| `measure(pid, options)` | `ProcessReport` (suspending) | One report measured over one interval. |
| `monitor(pid, options)` | `ProcessMonitor` | Call `sample()` when needed; rates are averaged since the previous call. |
| `watchSystem(interval)` | `Flow<SystemReport>` | Machine-wide reports. Never completes on its own. |
| `measureSystem(window)` | `SystemReport` (suspending) | One machine-wide report. |
| `systemMonitor()` | `SystemMonitor` | Pull-style machine-wide reports. |
| `systemInfo()` | `SystemInfo` | Static facts: operating system, CPU model, cores, memory. |
| `diskSpace(path)` | `DiskSpace` | Size and free space of the file system containing `path` (default `/`). |
| `isAlive(pid)` | `Boolean` | Whether the process exists and is not a zombie. |
| `currentPid` | `Int` | PID of the calling process. |

Example, from the README:

```kotlin
import procwatch.*
import kotlin.time.Duration.Companion.seconds

// A stream of reports. The Flow completes on its own when the process exits.
ProcWatch.watch(pid, MonitorOptions(interval = 1.seconds)).collect { r ->
    println("CPU ${r.cpu.usagePercent}%  RSS ${formatBytes(r.memory.residentBytes)}")
}

// One report, measured over a window (1 second by default).
val report = ProcWatch.measure(pid)
println(report.summary())

// Pull model for your own loop or scheduler.
val monitor = ProcWatch.monitor(pid)
val next = monitor.sample()
```

The first report of a flow arrives one interval after the start, because rates need two samples.
The flows are cold: each collector gets its own measurements. `ProcessMonitor` and
`SystemMonitor` are not thread-safe. The reasons are in [[Architecture#Samplers]].

## Options

`MonitorOptions` controls what a process report contains.

| Property | Default | Meaning |
| --- | --- | --- |
| `interval` | 1 second | Time between reports in `watch`, and the window of `measure`. |
| `collectThreads` | `false` | Fill `ProcessReport.threads` with per-thread CPU usage. |
| `collectConnections` | `true` | Fill `ProcessReport.network` with the TCP and UDP sockets. |
| `collectSystem` | `true` | Attach a `SystemReport` to every `ProcessReport`. |

## Reports

`cpu.usagePercent` is relative to one core, so a process using two full cores reports 200.
`cpu.normalizedPercent` is relative to the whole machine. Counters such as `disk.read`,
`contextSwitches` and the interface byte counts are `Counter` values with a `total` and a
`perSecond` rate. The tables of every field and its availability on macOS and Linux are in the
[README](../README.md).

## Errors

| Exception | When |
| --- | --- |
| `ProcessNotFoundException` | The process does not exist or is a zombie when monitoring starts; `measure` and `ProcessMonitor.sample()` also throw it when the process exits later. |
| `ProcessAccessDeniedException` | The operating system does not allow reading the core counters of the process. |
| `ProcWatchException` | Base class of both; also thrown by `diskSpace` for a path that cannot be read. |
| `IllegalArgumentException` | `pid` is not positive, or an interval is not positive and finite. |

When the process exits while a `watch` flow is collected, the flow completes normally.

## Permissions

- Processes of the current user can be read fully without elevated privileges.
- On macOS, reading another user's process requires root; without it
  `ProcessAccessDeniedException` is thrown.
- On Linux, CPU, memory, threads and state of another user's process can be read. Disk I/O, file
  descriptors and sockets need the same user or root, and are `null` otherwise.
- Machine-wide figures need no privileges on either system.

## Command-line demo

Build the executable as described in [[Build#Commands]], then run it:

```bash
procwatch/cli/build/bin/macosArm64/releaseExecutable/procwatch.kexe $(pgrep -x Finder) -t
```

```
Usage: procwatch [PID] [options]

  PID               process to watch (default: procwatch itself)
  -i, --interval MS refresh interval in milliseconds (default 1000)
  -t, --threads     show the busiest threads
  -n, --count N     stop after N reports
      --once        print a single report and exit (same as -n 1)
      --plain       do not clear the screen between reports
  -h, --help        show this help
```

Unless `--plain` is given, the screen is cleared before each report. The demo always collects
sockets and the machine section; `-t` adds the eight busiest threads.

| Exit code | When |
| --- | --- |
| 0 | Help was printed, the requested number of reports was shown, or the watched process exited. |
| 1 | The process was not found or access was denied. |
| 2 | An argument is unknown or has a bad value. |
