# AGENTS.md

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

Docs and specs are kept in Obsidian format. The repository root is the vault (`.obsidian/`);
notes live in `docs/` and start from `docs/Home.md`.

- Every note starts with YAML frontmatter: `title` and `tags` (the repository name plus the note
  type: `moc`, `overview`, `architecture`, `module`, `guide`, `reference`, `spec`, `research` or
  `adr`).
- Link notes with wiki-links (`[[Note]]`, `[[Note#Heading]]`, `[[Note|text]]`) and embed with
  `![[file]]`. Use Markdown links only for URLs and for source files and folders.
- Every new note is linked from `docs/Home.md` or from a note it links to. No orphan notes and no
  broken wiki-links.
- `README.md`, `AGENTS.md`, `CONTRIBUTING.md`, the changelog and the plan files stay plain GitHub
  Markdown.
- A change that alters behavior a note describes updates that note in the same pull request.

## CI workflows

`.github/workflows/*.yml` are generated from the CUE package in `ci/cue`, which takes the shared
rules from [pyrlyn/ci](https://github.com/pyrlyn/ci). Edit the CUE, never the YAML:

```bash
bash ci/cue/gen.sh         # write the workflows
bash ci/cue/gen.sh check   # fail when they differ
bash ci/cue/gen.sh update  # take the newest pyrlyn/ci, then write them
```
