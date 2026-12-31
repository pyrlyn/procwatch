---
title: Remaining work
tags:
  - procwatch
  - reference
---

# Remaining work

As of 2026-12-31 the library covers everything its [README](../README.md) lists for macOS and Linux.
The scope is complete; what is left is the first public release, tests on pull requests and three
edge cases. The tag `v0.1.0-rc.2` was uploaded to the Central Portal on 2026-12-03, and the README
says that it is not published yet.

## P1: first release

- [ ] **Run the tests on pull requests.** Only the website workflow runs there; the library is built
  when a tag is pushed. Done when a pull request runs the host tests on Linux and macOS.
  Source: [[Build#CI and publishing]].
- [ ] **Publish the first release.** Two formatting fixes landed after `rc.2`, so tag a new version,
  release the deployment in the Central Portal and update the README. Done when a project resolves
  `io.github.pyrlyn:procwatch` from Maven Central. Source: [README](../README.md),
  [#6](https://github.com/pyrlyn/procwatch/pull/6),
  [#11](https://github.com/pyrlyn/procwatch/pull/11).

## P2: correctness at the edges

- [ ] **Sampler and path edge cases.** Match cores by CPU number, so a core that goes offline does not
  shift the others; report no spike when the previous sample had no threads; do not return a
  truncated `readlink` result as a path. Done when each has a test.
  Source: [[2026-12-27-review-notes]].

## P3: polish

- [ ] **Refresh the build note.** [[Build]] names Gradle 9.8.2 and one workflow; the wrapper uses 9.9.4
  and there is a website workflow too.
  Source: [wrapper](../gradle/wrapper/gradle-wrapper.properties), [workflows](../.github/workflows/).

## In progress

[#10](https://github.com/pyrlyn/procwatch/pull/10) holds an unfinished SonarQube workflow; it needs a
decision to finish or close it. Dependency updates are listed in
[#9](https://github.com/pyrlyn/procwatch/issues/9).
