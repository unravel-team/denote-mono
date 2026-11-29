# Build release archives

Use a clean checkout with full Git history. In a colocated jj workspace,
leave an empty change directly above the commit to build. Run `make format`
before committing. Provision the Clojure CLI and Oracle GraalVM versions
printed by `bash scripts/release-tools.sh cli` and
`bash scripts/release-tools.sh graal`. The GraalVM distribution supplies
both the JDK and Native Image. If the JDK is outside the usual local macOS bundle directory, set
`GRAALVM_HOME` to that JDK. The build also requires the
project's check tools, a native compiler and the project dependencies.
The release workflow pins GraalVM (including `native-image`), the Clojure CLI,
and, on the style runner, clj-kondo, zprint, Rust/Cargo and tagref in
`scripts/release-tools.sh`. Both formatting commands read the tracked
`.zprint.edn` directly. All three runners install fish and check zsh
before the completion and installer tests (`scripts/ci-shells.sh`).
The runner image supplies Git, Make, the C compiler, linker and SDK. The
style runner includes rustup. Each image supplies sh/bash, curl, tar,
gzip, xz or unzip, shasum and standard Unix file and text utilities. Ubuntu also supplies apt and sudo.
These OS tools follow the runner image, not individually frozen packages.

Run `make release`. It checks the source, runs checks and tests, builds the
versioned JAR, and compiles one archive for this host. It unpacks the
archive, checks the executable's version, creates a note and rebuilds a
disposable wiki index. Find the verified archive and its one-entry
`SHA256SUMS` in `dist/`. No release target installs or publishes the CLI.
A local build does not test the two Linux targets on a Mac.

Linux builds use Ubuntu 24.04 on each architecture. The supported glibc
floor is **2.39** (Ubuntu 24.04), not a static musl build. The Apple Silicon build is unsigned by a developer identity and not notarized.

## Preview the notes

Install [git-cliff](https://git-cliff.org/docs/installation/) on `PATH` (tested with 2.14.2).
Run `make release-notes`. Like `make version`, this reads Git `HEAD`, not uncommitted edits.
The first preview starts
after `b1ede211` (`v0.7.120`). Later previews start after the highest
reachable release tag since that commit. Fetch the full release tags
before review. Only features and fixes appear. Breaking entries explain
what to change. The first preview omits the superseded pi workflow and a
repair to an unreleased wiki write command. Neither is a change to a
published feature. Do not commit the generated notes: a commit changes
the version.

## Publish as the owner

Run this command from the reviewed checkout. The script is private to the owner.

```sh
fish .agents/plans/release-next/publish-denote.fish
```

Use fish, jj, Git, jq, git-cliff and an owner-authenticated GitHub CLI.
The script pins the approved commit. Leave an empty jj change directly above it.
For the retry after `v2.0.173` was not published, type `v2.0.176`.
Local and remote main can equal the candidate or be its ancestors. The script checks origin, formats the source, runs the gates and builds the
host archive. It shows the pending commits and release notes before asking for the tag. Use `--dry-run` for an
offline rehearsal: it uses the cached remote bookmark and stops before the tag prompt.
It does not move bookmarks or create tags.

Type the displayed tag to publish. The script moves local main to the approved
commit. If remote main is behind, it pushes without force. It then dispatches
the native build workflow.
**At that point the source is public, but there is no binary release.**
This Mac cannot build the Linux native images. Each of the three workflow
runners builds, unpacks and checks its own executable's embedded version.
The script prints job states for the exact dispatch every 15 seconds. If a
job fails, it names the job and stops without waiting for the others. Open
the run URL in the recovery message. The other jobs can still be running.
On success the script checks the workflow, commit,
jobs and archive checksums. It runs the downloaded Mac executable's version
check against the locally rebuilt version. Archive bytes need not be identical.

Only then does the script create an annotated tag, push it and create the release
with three archives, one checksum manifest and the source link. It refuses
existing tags and releases. On failure, use the stage and recovery step printed
by the script. Check remote state before retrying a write whose result is unknown.
Never move a public tag or overwrite a release. After publication, run
`denote update`, then `denote --version`.
