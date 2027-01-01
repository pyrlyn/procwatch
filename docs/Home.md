---
title: procwatch documentation
tags:
  - procwatch
  - moc
---

# procwatch documentation

procwatch is a Kotlin/Native library that reports the resource usage of a process and of the
whole machine in real time, on macOS and Linux. Start with [[Overview]].

## Understand the project

- [[Overview]]: what the library does, who it is for and its current state.
- [[Architecture]]: probes, samplers and the public facade, and how a report is produced.
- [[Modules]]: the two Gradle projects, their source sets and files.

## Work with the code

- [[Build]]: toolchain, Gradle tasks, tests, CI and the publishing workflow.
- [[Usage]]: adding the dependency, the API entry points, errors, permissions and the
  command-line demo.
- [[remaining-work]]: what is left to do, by priority.

## Root files

- [README](../README.md): project page with the full tables of measured fields per platform.
- [procwatch/Module.md](../procwatch/Module.md): module page included in the generated API
  reference (Dokka).
- [LICENSE](../LICENSE): Apache License 2.0.
