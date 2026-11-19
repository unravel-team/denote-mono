# Agent CLI validation

This report covers local validation of the agent CLI on macOS with arm64. No user installation took place.

## Changes and evidence

The review inventory and replacement design are in [agent-cli-plan.md](agent-cli-plan.md).
ADR 0021 supersedes the pi-session architecture.
The [architecture overview](architecture/architecture.html) and [detailed design](architecture/design.html) describe the implemented code.

The new CLI exposes start, status, read, new, update, link, finish, history, index, log, and structural lint.
Skill show prints the compiled workflow. Skill setup installs a stable discovery loader.
The old ingest/query orchestration, deep lint, pi launcher, environment-selected run state, and model defaults are removed.
The obsolete hidden Python capture launcher and its static pi guide are also removed.
No Python, JavaScript, or Zig implementation files remain tracked.

## Quality gates

The final Clojure source passed these commands, in order:

```sh
make format
make check
make test
make native
```

`make check` passed tagref, clj-kondo, zprint, and reflection checks.
The test suite passed 162 tests with 1078 assertions and no failures or errors.
The native build passed with GraalVM 25 on darwin/arm64.
The final artifact remains at `projects/denote-cli/target/denote`.
The architecture decision records also passed validation.

A search of production components, bases, project dependencies, build files, release scripts, and installation scripts found no remaining agent launch or model configuration paths.
Historical ADRs retain the old decisions as history.
The plan lists the old paths with baseline file and line evidence.

## Observable CLI contracts

The file-backed CLI tests exercise independent invocations, not a simulated agent:

- Source capture and read, with explicit persistent run selection.
- Note identifiers, parent placement, Sources, body replacement, and reciprocal links.
- New structural lint rejection, repair, successful finish, and incomplete handoff.
- Terminal finish retries without duplicated ingest log entries.
- History and status across CLI calls.
- Raw capture preservation after content changes without an mtime change.
- Unknown source citations, missing raw files, path escape, and symlink refusal.
- Explicit query/audit logs without multiline entry injection.
- Removed agent commands and flags returning usage errors.
- Skill guide delivery without configuration and repeated temporary installation.
- Refusal of unrelated files, directories, modified loaders, extra files, and symlink payloads.

Source extraction tests retain controlled HTTP and PDF fixtures.
They do not prove a live external website or scanned-PDF OCR.
The source, provenance, scaffold, index, filename, and structural lint component tests remain separate contracts.
Obsolete tests that simulated pi launches were removed with their production owner.
No test-only agent callback or compatibility wrapper remains.

A review regression for owner-written notes failed before its repair.
Update returned exit code 3 with `An updated note needs provenance`.
After repair, the CLI retains the existing `Written by hand` declaration and the regression passes.
The tool does not invent that declaration for new agent-written notes.

## Native executable smoke

An isolated smoke invokes the actual native executable through separate processes.
It creates a temporary configuration and wiki, then exercises source capture/read, start/status/history, new/update/link, finish retry, log, lint, and skill show/setup.
It also makes sure that removed query/deep-lint paths return usage errors.
The smoke passed on the latest Clojure implementation.
The smoke test installs the skill only in a temporary directory.
It does not write to `~/.agents`, `~/.claude`, or the installed denote binary.

The actual binary also printed its new top-level help and complete `denote skill show` output successfully.
The full workflow guide lives in `components/skill/src/denote_mono/skill/guide.clj`.

## Architecture artifacts

The four editable scenes have sibling rendered PNGs.
Both HTML pages inline all four images and contain no external scripts.
The builder asserts these properties.
The built pages are under 1 MB each and remain tracked.

See [architecture/README.md](architecture/README.md) for instructions to open or export the scenes.

## Optional local installation

From the repository root, run these commands to install the binary and its skill loader:

```sh
install -m 755 projects/denote-cli/target/denote "$HOME/.local/bin/denote"
"$HOME/.local/bin/denote" --version
"$HOME/.local/bin/denote" skill show
"$HOME/.local/bin/denote" skill setup --target "$HOME/.agents/skills"
```

Setup refuses an unrelated or modified destination. It has no force replacement option.
If setup reports a collision, inspect the destination before changing it.

## Limits

This evidence covers local deterministic behavior, not editorial quality or source coverage.
Only darwin/arm64 native execution was tested.
A successful finish does not make the calling agent a sandboxed process.
Run records and locks do not provide a transaction across the entire wiki.
No user binary or skill installation is implied by a successful rebuild.
