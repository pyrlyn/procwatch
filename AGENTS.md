# AGENTS.md

Before changes, read the current
[Pyrlyn organization policy](https://github.com/pyrlyn/.github/blob/main/docs/Home.md),
including the Markdown filename rule. Apply only
[engineering profiles](https://github.com/pyrlyn/.github/blob/main/docs/profiles/index.md)
relevant to this repository.

Follow more-specific project and nested agent instructions without silently waiving
mandatory organization safety or owner-approval rules. If applicable instructions conflict
or the canonical policy is unavailable for a policy-sensitive change, ask the maintainer.

If an AGENTS.md or CLAUDE.md exists higher in the tree, follow it too; on conflict, ask the creator.

## What this repo is

procwatch is a Kotlin/Native library that reports the resource usage of a process (by PID) and of
the whole machine in real time, on macOS and Linux. The library reads the operating system
directly and depends only on `kotlinx-coroutines-core`. It is published as
`io.github.pyrlyn:procwatch`; a command-line demo is built from the same repository.

| Path | Role |
| --- | --- |
| `procwatch/` | Library, Gradle project `:procwatch` (public API in package `procwatch`) |
| `procwatch/cli/` | Command-line demo, Gradle project `:procwatch:cli` |
| `procwatch/Module.md` | Module page included in the Dokka API reference |
| `docs/` | Documentation vault, starts at `docs/Home.md` |

## Documentation

The repository root is the Obsidian vault (`.obsidian/`); notes live in `docs/` and start
from `docs/Home.md`. This vault uses internal wiki-links and embeds; use
Markdown links for external URLs and source files.
Follow the [organization Markdown vault rules](https://github.com/pyrlyn/.github/blob/main/docs/markdown-vault.md).

## CI workflows

The project-specific CUE definitions are in `ci/cue` and use [pyrlyn/ci](https://github.com/pyrlyn/ci).
Follow the [CUE-generated CI profile](https://github.com/pyrlyn/.github/blob/main/docs/profiles/ci-cue.md).
Use these actual generator commands:

```bash
bash ci/cue/gen.sh         # write the workflows
bash ci/cue/gen.sh check   # fail when they differ
bash ci/cue/gen.sh update  # take the newest pyrlyn/ci, then write them
```
