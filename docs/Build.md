---
title: Build and test
tags:
  - procwatch
  - guide
---

# Build and test

## Toolchain

| Tool | Version | Source |
| --- | --- | --- |
| Gradle | 9.8.2, through the wrapper | [`gradle/wrapper/gradle-wrapper.properties`](../gradle/wrapper/gradle-wrapper.properties) |
| Kotlin Multiplatform | 2.4.21 | [`gradle/libs.versions.toml`](../gradle/libs.versions.toml) |
| kotlinx-coroutines | 1.11.0 | `gradle/libs.versions.toml` |
| Dokka | 2.2.0 | `gradle/libs.versions.toml` |
| com.vanniktech.maven.publish | 0.37.0 | `gradle/libs.versions.toml` |
| JDK | 17 or newer per the [README](../README.md); the publishing workflow uses Temurin 21 | README, workflow |

The Gradle wrapper downloads Gradle, and the Kotlin plugin downloads the Kotlin/Native toolchain.
[`gradle.properties`](../gradle.properties) enables the build cache, the configuration cache and
cinterop commonization.

The macOS targets need a macOS host. According to the publishing workflow, a macOS host also
cross-compiles the Linux targets.

## Commands

Run the tests for the host target:

```bash
./gradlew :procwatch:macosArm64Test          # on Linux: linuxX64Test / linuxArm64Test
```

The native test task runs the common tests and the live tests against the real operating system.
The test files are listed in [[Modules#Tests]].

Generate the API reference as HTML in `procwatch/build/dokka`:

```bash
./gradlew :procwatch:dokkaGenerate
```

Publish the library to the local Maven repository:

```bash
./gradlew :procwatch:publishToMavenLocal
```

Build the command-line demo:

```bash
./gradlew :procwatch:cli:linkReleaseExecutableMacosArm64
```

The executable is written to
`procwatch/cli/build/bin/macosArm64/releaseExecutable/procwatch.kexe`. Running it is described in
[[Usage#Command-line demo]].

No lint or formatting task is configured.

## CI and publishing

[`.github/workflows/ci.yml`](../.github/workflows/ci.yml) runs the tests. It starts on a push to
`main` and once for a pull request to `main`, when it is opened, reopened or marked ready for
review; drafts and later pushes start nothing. Comment `/ci` or `run ci` on the pull request to run
it for the last commit ([`ci-command.yml`](../.github/workflows/ci-command.yml)); this needs write
access. The jobs run in this order, and a failed one stops the rest:

| Job | Runner | What it runs |
| --- | --- | --- |
| `workflows` | Linux | `bash ci/cue/gen.sh check`: the workflow files match `ci/cue`. |
| `linux` | `ubuntu-latest` | `./gradlew :procwatch:linuxX64Test` and the compilation of the demo. |
| `macos` | `macos-latest` | `./gradlew :procwatch:macosArm64Test`. |
| `manual-result` | Linux | Only on a manual run: copies the result to the commit. |

No job runs the tests for `linuxArm64` or `macosX64`.

[`.github/workflows/publish-central.yml`](../.github/workflows/publish-central.yml) runs when a tag
starting with `v` is pushed, on a macOS runner:

1. It checks that the tag equals `v` followed by `VERSION_NAME` from `gradle.properties` and
   stops otherwise.
2. It runs `./gradlew --no-daemon :procwatch:publishToMavenCentral` with signing enabled.

This uploads a signed deployment of the `:procwatch` library, not the demo, to the Central
Portal. According to the workflow comments, the deployment waits there until it is released by
hand.

Group, version and POM metadata come from `gradle.properties` (`GROUP`, `VERSION_NAME`, `POM_*`).
Signing is off for local builds, so `publishToMavenLocal` works without keys.

Dependency updates are proposed by Renovate ([`renovate.json`](../renovate.json)).
