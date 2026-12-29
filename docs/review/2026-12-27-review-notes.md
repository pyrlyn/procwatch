# Review notes (Dec 27)

Third review pass over `main` at `66695a9` (whole library: procfs parsers, samplers, formatting,
the Linux probe and the libproc/sysctl calls of the macOS probe). No bug that needs a fix PR was
found; these are edge cases and robustness remarks.

## 1. Per-core CPU usage is matched by list position, not by CPU number

`procwatch/src/commonMain/kotlin/procwatch/internal/ProcFs.kt:141-142` sorts the `cpuN` lines and then
drops the CPU number; `Samplers.kt:190-194` pairs the current and previous lists by position and
labels each `CoreUsage` with that position. `/proc/stat` lists online CPUs only, so when a CPU goes
offline or comes back between two samples (`/sys/devices/system/cpu/cpuN/online`, some ARM boards,
VMs with hot-plugged vCPUs) every core after it is compared with its neighbour's previous counters
(deltas come out as 0 or as since-boot values) and is reported under the wrong index. Suggestion:
keep the CPU number in the raw sample (for example a `coreIds` list next to `coreTicks`) and match
by it.

## 2. Thread usage spikes after a sample without threads

`Samplers.kt:144,157`: when the previous sample has no thread list (`/proc/<pid>/task` was
unreadable once, or `collectThreads` was off for the first read), every thread is treated as created
during the window, and its whole lifetime CPU time is divided by one interval. A long-running
thread then reports thousands of percent for one sample. Suggestion: report 0 % (or no usage) when
`prev.threads` is null, and keep "created during the window" for ids missing from a real list.

## 3. A truncated `readlink` result is returned as a path

`procwatch/src/linuxMain/kotlin/procwatch/internal/Files.kt:62-65` reads at most 4096 bytes and does not
check whether the result filled the buffer. `readlink` does not NUL-terminate or signal truncation,
so a longer target (an executable path deep in a container overlay) comes back cut off and looks
valid. Suggestion: return null (or retry with a larger buffer) when `n == capacity`.
