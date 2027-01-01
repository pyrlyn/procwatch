---
title: Modules
tags:
  - procwatch
  - module
---

# Modules

The Gradle build ([`settings.gradle.kts`](../settings.gradle.kts)) has two projects: the library
`:procwatch` and the command-line demo `:procwatch:cli`. Both are Kotlin Multiplatform projects
with the targets `macosArm64`, `macosX64`, `linuxX64` and `linuxArm64`.

## :procwatch (library)

Path: [`procwatch/`](../procwatch). Depends on `kotlinx-coroutines-core` (exported as `api`).
This is the only published project. How the parts work together is in [[Architecture]].

### Public API: package `procwatch`

Path: [`procwatch/src/commonMain/kotlin/procwatch/`](../procwatch/src/commonMain/kotlin/procwatch).

| File | Contents |
| --- | --- |
| `ProcWatch.kt` | The entry point object `ProcWatch`, and the pull-style `ProcessMonitor` and `SystemMonitor`. |
| `MonitorOptions.kt` | `MonitorOptions`: interval and what to collect. |
| `ProcessReport.kt` | `ProcessReport` and its parts: `ProcessInfo`, `ProcessCpu`, `ProcessMemory`, `ProcessDisk`, `ThreadReport`, `RunState`, `Counter`. `ProcessReport.summary()` gives a one-line description. |
| `SystemReport.kt` | `SystemReport` and its parts: `SystemCpu`, `CoreUsage`, `SystemMemory`, `SwapUsage`, `LoadAverage`, `SystemNetwork`, `NetworkInterfaceReport`; also `SystemInfo` and `DiskSpace`. |
| `Network.kt` | `ProcessNetwork`, `SocketConnection`, `TransportProtocol`, `AddressFamily`, `TcpState`. |
| `Errors.kt` | `ProcWatchException`, `ProcessNotFoundException`, `ProcessAccessDeniedException`. |
| `Format.kt` | `formatBytes`, which formats a byte count with binary units. |

### Internals: package `procwatch.internal`

| Source set | File | Contents |
| --- | --- | --- |
| `commonMain` | `internal/Probe.kt` | `PlatformProbe`, the `expect fun platformProbe()`, and the raw sample types `RawProcess`, `RawThread`, `RawSystem`, `RawInterface`, `CpuTicks`. |
| `commonMain` | `internal/Samplers.kt` | `Sampler`, `ProcessSampler`, `SystemSampler`, `pollingFlow`, `tickDelta`. |
| `commonMain` | `internal/ProcFs.kt` | `ProcFs`: parsers for the Linux `/proc` text formats, and `formatIp`. |
| `nativeMain` | `internal/Posix.kt` | Calls shared by both systems: current PID, process existence, load average, `uname`, error text. |
| `macosMain` | `internal/DarwinProbe.kt` | `DarwinProbe`, the macOS implementation of `PlatformProbe`. |
| `linuxMain` | `internal/LinuxProbe.kt` | `LinuxProbe`, the Linux implementation of `PlatformProbe`. |
| `linuxMain` | `internal/Files.kt` | File helpers for `/proc`: `readText`, `readTextOrNull`, `readLink`, `listDir`. |

[`procwatch/src/nativeInterop/cinterop/machtime.def`](../procwatch/src/nativeInterop/cinterop/machtime.def)
binds `mach/mach_time.h` for the macOS targets, in the package `procwatch.internal.mach`.

### Tests

| Source set | File | Tests | What they cover |
| --- | --- | --- | --- |
| `commonTest` | `FormatTest.kt` | 3 | Byte and number formatting. |
| `commonTest` | `internal/ProcFsTest.kt` | 14 | The `/proc` parsers, on fixed text. |
| `commonTest` | `internal/SamplerTest.kt` | 11 | Rate and percentage arithmetic with a fake probe and clock. |
| `nativeTest` | `LiveTest.kt` | 10 | The real operating system: the test process itself, a spawned `sleep` process, a zombie and a local listening socket. `TestProcesses.kt` holds the helpers. |
| `linuxTest` | `internal/FilesTest.kt` | 2 | `readLink` on real symbolic links, around the size of its buffer. |

### Other files

[`procwatch/Module.md`](../procwatch/Module.md) is the module and package description that Dokka
includes in the generated API reference. It uses Dokka's own heading and link syntax.

## :procwatch:cli (command-line demo)

Path: [`procwatch/cli/`](../procwatch/cli). Depends on `:procwatch`. One file,
[`Main.kt`](../procwatch/cli/src/commonMain/kotlin/procwatch/cli/Main.kt), with the entry point
`procwatch.cli.main`. Each target builds an executable with the base name `procwatch`.

`main` parses the arguments, prints a header from `ProcWatch.systemInfo()`, collects
`ProcWatch.watch(...)` and renders every report as text: process, CPU, memory, disk, threads,
sockets, optional top threads and a machine section with per-core bars. The options are listed in
[[Usage#Command-line demo]].
