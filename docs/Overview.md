---
title: Overview
tags:
  - procwatch
  - overview
---

# Overview

procwatch is a Kotlin/Native library for monitoring one process by PID and the machine it runs
on. For a process it reports CPU usage (total and optionally per thread), memory, disk I/O,
thread count, open file descriptors, context switches, page faults and TCP/UDP sockets. For the
machine it reports per-core CPU load, memory and swap, load average, per-interface network
throughput, uptime, static system information and free disk space.

It is for Kotlin/Native programs on macOS and Linux that need these figures without calling
external tools. The library reads them directly from the operating system: `libproc`, Mach host
statistics and `sysctl` on macOS, `/proc` and `/sys` on Linux. Its only dependency is
`kotlinx-coroutines-core`.

## Current state

- Targets: `macosArm64`, `macosX64`, `linuxX64`, `linuxArm64`. Windows, iOS and the JVM are not
  supported.
- The version in [`gradle.properties`](../gradle.properties) is `0.1.0-rc.2`, with the Maven
  coordinates `io.github.pyrlyn:procwatch`. The [README](../README.md) states that this release
  is not published to Maven Central yet.
- The public API is in the package `procwatch`, compiled with `explicitApi()` and documented with
  KDoc.
- A command-line demo, `:procwatch:cli`, shows the reports as a refreshing text dashboard. It is
  not published.

Known limits, from the README and the code:

- macOS provides no I/O-wait figure and no per-process swap.
- Per-process network traffic is not available on either system without privileged mechanisms;
  a process report lists sockets, and throughput comes from the machine's interfaces.
- On Linux, sockets are read from the process's own network namespace.
- Some fields are `null` when the operating system does not allow the current user to read them.
  See [[Usage#Permissions]].

## Related projects

procwatch depends on no other pyrlyn project. [`renovate.json`](../renovate.json) extends the
shared Renovate configuration from `pyrlyn/.github`.

## License

Apache License 2.0, see [LICENSE](../LICENSE).
