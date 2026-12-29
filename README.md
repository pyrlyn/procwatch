> [!WARNING]
> **In development.** This project has no stable release yet.

<h1><picture><source media="(prefers-color-scheme: dark)" srcset="assets/logo-dark.svg"><img src="assets/logo.svg" width="32" height="32" align="absmiddle" alt=""></picture> procwatch</h1>

A **Kotlin/Native** library for real-time monitoring of a process by PID:
CPU load (total and per thread), memory, disk I/O, threads, file
descriptors, and network sockets. Plus the state of the whole machine: load
of each core, free memory and swap, load average, traffic per network
interface, and free disk space.

- Platforms: **macOS** (arm64, x64) and **Linux** (x64, arm64).
- No external dependencies except `kotlinx-coroutines`. Data is taken
  directly from the OS: `libproc`/Mach/`sysctl` on macOS, `/proc` and `/sys`
  on Linux.
- The public API is fully documented (KDoc), and `explicitApi()` is enabled.

## Quick start

```kotlin
import procwatch.*
import kotlin.time.Duration.Companion.seconds

// 1. A stream of reports. The Flow completes on its own when the process exits.
ProcWatch.watch(pid, MonitorOptions(interval = 1.seconds)).collect { r ->
    println("CPU ${r.cpu.usagePercent}%  RSS ${formatBytes(r.memory.residentBytes)}")
    r.system?.cpu?.cores?.forEach { println("  cpu${it.index}: ${it.usagePercent}%") }
}

// 2. One report, measured over a window (1 second by default).
val report = ProcWatch.measure(pid)
println(report.summary())   // pid 1234 (java) SLEEPING cpu 12.5% mem 512.0 MiB thr 41 fd 120 ...

// 3. Pull model for your own loop or scheduler.
val monitor = ProcWatch.monitor(pid)
while (true) {
    delay(500)
    val r = monitor.sample()          // percentages and rates are computed from the previous call
}
```

System only, without a process:

```kotlin
ProcWatch.watchSystem(2.seconds).collect { s ->
    println("CPU ${s.cpu.usagePercent}%, free ${formatBytes(s.memory.availableBytes)}")
    println("net ↓ ${formatBytes(s.network.received.perSecond.toLong())}/s")
}
val info = ProcWatch.systemInfo()     // OS, kernel, CPU model, core count, RAM size, boot time
val disk = ProcWatch.diskSpace("/")   // total / free / available
```

### Settings

```kotlin
MonitorOptions(
    interval = 1.seconds,        // polling period, also the window for percentages and rates
    collectThreads = false,      // list of threads with CPU load for each
    collectConnections = true,   // TCP/UDP sockets of the process
    collectSystem = true,        // attach a SystemReport to every ProcessReport
)
```

### Errors

| Exception | When |
|---|---|
| `ProcessNotFoundException` | the process does not exist (or is a zombie) when monitoring starts |
| `ProcessAccessDeniedException` | the OS does not allow reading the process counters (another user's process on macOS) |
| `IllegalArgumentException` | `pid <= 0`, or the interval is not positive |

When the process exits during monitoring, `watch` simply completes the Flow, and
`ProcessMonitor.sample()` throws `ProcessNotFoundException`. If the PID has already
been reused, this is detected by a changed start time and is treated as termination.

## What is measured

### Process — `ProcessReport`

| Field | macOS | Linux |
|---|---|---|
| `cpu.usagePercent` — % of one core (200% = two cores) | ✓ | ✓ |
| `cpu.normalizedPercent` — % of the whole machine | ✓ | ✓ |
| `cpu.userPercent`, `systemPercent`, `userTime`, `systemTime` | ✓ | ✓ |
| `memory.residentBytes` (RSS), `virtualBytes`, `percentOfTotal` | ✓ | ✓ |
| `memory.footprintBytes` (as in Activity Monitor) | ✓ | — |
| `memory.peakBytes` | peak footprint | `VmHWM` |
| `memory.swapBytes` | — | `VmSwap` |
| `disk.read` / `disk.written` (total and per second) | ✓ | ✓¹ |
| `threadCount`, `threads` (per-thread load, name, state) | ✓ | ✓ (+ last core) |
| `openFileDescriptors` | ✓ | ✓¹ |
| `contextSwitches`, `pageFaults` (total and per second) | ✓ | ✓ |
| `network.connections` — TCP/UDP, IPv4/IPv6, addresses, ports, state | ✓ | ✓¹ |
| `info` — name, path, arguments, parent, uid, start time, state | ✓ | ✓ |

¹ For another user's processes the Linux kernel hides `/proc/<pid>/{io,fd}`, so these
fields will be `null`; CPU and memory remain available.

### System — `SystemReport`

| Field | macOS | Linux |
|---|---|---|
| `cpu.usagePercent`, `userPercent`, `systemPercent`, `idlePercent` | ✓ | ✓ |
| `cpu.ioWaitPercent` | — | ✓ |
| `cpu.cores` — load of each logical core | ✓ | ✓ |
| `memory` — total, available, free, cache, swap | ✓ | ✓ (`MemAvailable`) |
| `loadAverage` (1/5/15 min) | ✓ | ✓ |
| `network.interfaces` — bytes, packets, errors per interface, rate | ✓ | ✓ |
| `network.received` / `sent` — sum over up non-loopback interfaces | ✓ | ✓ |
| `uptime` | ✓ | ✓ |

## Access permissions

- **Your own processes** are fully available without elevated privileges.
- **macOS, other users' processes** (including system ones, e.g. PID 1): `proc_pidinfo` requires
  root, so without `sudo` you get `ProcessAccessDeniedException`.
- **Linux, other users' processes**: CPU, memory, threads and state can be read; disk, descriptors and
  sockets — only for the same user or as root (`CAP_SYS_PTRACE`).
- System metrics do not require privileges on either platform.

## How it works

- Each sample is raw cumulative OS counters. Percentages and rates are computed from the
  difference between two samples, so the first report arrives one interval after start.
- Reads run on `Dispatchers.IO`; `watch` is a cold Flow, follows a monotonic clock and
  skips ticks if the collector cannot keep up.
- Total CPU load is the sum of per-core deltas. This correctly handles overflow of
  32-bit tick counters on macOS.
- Thread CPU time on macOS arrives in Mach ticks and is converted to nanoseconds via
  `mach_timebase_info` (on Apple Silicon 1 tick ≠ 1 ns).
- Sockets: on macOS via `proc_pidfdinfo`, on Linux — by matching inodes from
  `/proc/<pid>/fd` with the tables in `/proc/<pid>/net/{tcp,tcp6,udp,udp6}`.

## Using from Maven Central

Releases go to Maven Central as `io.github.pyrlyn:procwatch` (a Kotlin Multiplatform library for
`macosArm64`, `macosX64`, `linuxX64` and `linuxArm64`). The first release is `0.1.0-rc.2`; it is not published yet.

```kotlin
// build.gradle.kts of a Kotlin Multiplatform project
repositories { mavenCentral() }

kotlin {
    sourceSets.nativeMain.dependencies {
        implementation("io.github.pyrlyn:procwatch:0.1.0-rc.2")
    }
}
```

## Documentation

The notes in [docs/](docs/Home.md) cover the architecture, modules, build and usage (the repository is an Obsidian vault).

## Build

JDK 17+ is required; the Gradle Wrapper and the Kotlin/Native toolchain will be downloaded automatically.

```bash
./gradlew :procwatch:macosArm64Test          # tests (on Linux: linuxX64Test / linuxArm64Test)
```

```bash
./gradlew :procwatch:dokkaGenerate           # HTML documentation in procwatch/build/dokka
```

```bash
./gradlew :procwatch:publishToMavenLocal     # io.github.pyrlyn:procwatch:0.1.0-rc.2
```

Using it from another Kotlin Multiplatform project:

```kotlin
kotlin {
    sourceSets.nativeMain.dependencies {
        implementation("io.github.pyrlyn:procwatch:0.1.0-rc.2")
    }
}
```

## Demo: command-line utility

The `procwatch/cli` module (Gradle project `:procwatch:cli`) is a top-like dashboard built on this API.

```bash
./gradlew :procwatch:cli:linkReleaseExecutableMacosArm64
```

```bash
procwatch/cli/build/bin/macosArm64/releaseExecutable/procwatch.kexe $(pgrep -x Finder) -t
```

Options: `-i/--interval MS`, `-t/--threads` (the busiest threads), `-n/--count N`,
`--once`, `--plain` (no screen clearing). Without a PID it monitors itself.

## Limitations

- macOS and Linux only. Windows, iOS and JVM are not supported.
- On macOS there is no `ioWait` and no per-process swap — the OS does not provide them.
- Per-process network traffic (bytes per second) is not provided by either OS without
  privileged mechanisms (eBPF, `nettop`/NetworkStatistics). So for a process you get
  the connection list, and rates come from the system's interfaces.
- Linux: sockets are taken from the process's own network namespace; containers with a
  separate `/proc` must be monitored from inside the container.
