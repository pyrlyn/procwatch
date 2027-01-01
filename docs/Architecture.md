---
title: Architecture
tags:
  - procwatch
  - architecture
---

# Architecture

The library has three layers. A platform probe reads raw cumulative counters from the operating
system. Samplers keep the previous raw sample and turn each pair of samples into a report with
rates and percentages. The public object `ProcWatch` offers the samplers in three styles: a
flow, a one-shot measurement and a pull-style monitor.

```mermaid
flowchart TD
    App[Caller] --> PW["ProcWatch (public facade)"]
    PW -->|watch / watchSystem| PF[pollingFlow]
    PW -->|measure / monitor| PS
    PW -->|measureSystem / systemMonitor| SS
    PF --> PS[ProcessSampler]
    PF --> SS[SystemSampler]
    PS -->|collectSystem| SS
    PS --> PP[PlatformProbe]
    SS --> PP
    PP --> DP["DarwinProbe (macOS): libproc, Mach, sysctl"]
    PP --> LP["LinuxProbe: /proc, /sys"]
    LP --> PFS["ProcFs (text parsers)"]
    PS --> PR[ProcessReport]
    SS --> SR[SystemReport]
```

## Platform probe

`PlatformProbe` ([`Probe.kt`](../procwatch/src/commonMain/kotlin/procwatch/internal/Probe.kt)) is
an internal interface declared in common code. `platformProbe()` is an `expect` function with one
`actual` implementation per operating system: `DarwinProbe` and `LinuxProbe`. A probe returns
`RawProcess` and `RawSystem` objects that hold cumulative values only: CPU time in nanoseconds,
byte and packet totals, tick counters per core. It computes no rates.

A raw field that the operating system refuses to reveal is `null`, and the report field built
from it is `null` as well. Only a failure to read the core counters raises an exception:
`ProcessNotFoundException` or `ProcessAccessDeniedException`.

- `DarwinProbe` uses `proc_pidinfo`, `proc_pid_rusage`, `proc_pidfdinfo` and `proc_pidpath` for
  processes, `host_processor_info` and `host_statistics64` for CPU and memory, and `sysctl` for
  system facts, swap, arguments and interface counters. It does not use `task_for_pid`. Thread
  CPU time arrives in Mach ticks and is converted to nanoseconds with `mach_timebase_info`, the
  one API that needs the cinterop definition `machtime.def`.
- `LinuxProbe` reads text files under `/proc` and `/sys` and passes them to `ProcFs`. Sockets are
  found by matching the socket inodes in `/proc/<pid>/fd` against the tables in
  `/proc/<pid>/net/{tcp,tcp6,udp,udp6}`.

`ProcFs` holds the Linux text parsers in common code, with no system calls, so they are tested on
every target, including macOS.

## Samplers

[`Samplers.kt`](../procwatch/src/commonMain/kotlin/procwatch/internal/Samplers.kt) defines
`ProcessSampler` and `SystemSampler`. Each takes one raw sample when it is created and, on every
`next()` call, takes another, computes the difference over the elapsed monotonic time and stores
the new sample as the baseline. This is why the first report arrives one interval after the
start.

- Process CPU percent is the CPU time spent in the window divided by the window length, so 100%
  means one full core. `normalizedPercent` divides that by the number of logical cores.
- Machine CPU load is computed per core from tick deltas, and the machine total is the sum of
  the per-core deltas. `tickDelta` tolerates wrap-around of the 32-bit counters macOS reports.
- Cores are matched between samples by their OS number, because Linux lists online cores only. A
  core missing from the previous sample has no window yet: it shows 0% and adds nothing to the total.
- Thread usage is the CPU time spent since the previous thread list. A thread missing from that list
  was created during the window. When the previous sample had no list at all, every thread shows 0%.
- Rates of counters (disk bytes, context switches, page faults, interface bytes and packets) are
  the difference divided by the window, never negative.
- The executable path and the arguments are read once, when the sampler is created.
- `ProcessSampler.next()` returns `null` when the process is gone. A changed start time for the
  same PID means the PID was reused, and is treated the same way.
- With `collectSystem` enabled, a `ProcessSampler` owns a `SystemSampler` on the same clock and
  attaches its report to every process report.

The clock is injected, so the sampler tests run against a fake probe and a fake time source.

## Facade and pacing

`ProcWatch` ([`ProcWatch.kt`](../procwatch/src/commonMain/kotlin/procwatch/ProcWatch.kt)) creates
the platform probe lazily and validates arguments.

- `watch` and `watchSystem` return a cold flow built by `pollingFlow`. Sampling runs on
  `Dispatchers.IO`; emission happens in the collector's context. The flow is paced against a
  monotonic deadline, and when the collector is slower than the interval the missed ticks are
  skipped. `watch` completes when the sampler returns `null`; `watchSystem` never completes on
  its own.
- `measure` and `measureSystem` create a sampler, wait one interval and return one report.
  `measure` throws `ProcessNotFoundException` when the process exits during the wait.
- `monitor` and `systemMonitor` return `ProcessMonitor` and `SystemMonitor`, thin wrappers whose
  `sample()` calls `next()` directly on the calling thread. They are not thread-safe.

The API is described from the caller's side in [[Usage]]. The files of each layer are listed in
[[Modules]].
