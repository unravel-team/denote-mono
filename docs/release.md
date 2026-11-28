# Build release archives

Use a clean checkout with full Git history. In a colocated jj workspace,
leave an empty change directly above the commit to build. Run `make format`
before committing. Provision the Clojure CLI and Oracle GraalVM versions
printed by `bash scripts/release-tools.sh cli` and
`bash scripts/release-tools.sh graal`. The GraalVM distribution supplies
both the JDK and Native Image. If the JDK is outside the usual local macOS bundle directory, set
`GRAALVM_HOME` to that JDK. The build also requires the
project's check tools, a native compiler and the project dependencies.

Run `make release`. It checks the source, runs checks and tests, builds the
versioned JAR, and compiles one archive for this host. It unpacks the
archive, checks the executable's version, creates a note and rebuilds a
disposable wiki index. Find the verified archive and its one-entry
`SHA256SUMS` in `dist/`. No release target installs or publishes the CLI.
A local build does not test the other three targets.

Linux builds use Ubuntu 24.04 on each architecture. The supported glibc
floor is **2.39** (Ubuntu 24.04), not a static musl build. The macOS builds
are unsigned by a developer identity and not notarized. Intel macOS uses
the last compatible GraalVM patch. Read [ADR 0010](adr/0010-distribute-as-a-graalvm-native-image-with-build-time-clojure-initialization.md)
before approving that runtime for distribution.

## Preview the notes

With git-cliff 2.14.2 on `PATH`, run `make release-notes`. Like the build,
this reads Git `HEAD`, not uncommitted edits. The first 1.2 preview starts
after `b1ede211` (`v0.7.120`). Later previews start after the highest
reachable release tag since that commit. Fetch the full release tags
before review. Only features and fixes appear. Breaking entries explain
what to change. The first preview omits the superseded pi workflow and a
repair to an unreleased wiki write command. Neither is a change to a
published feature. Do not commit the generated notes: a commit changes
the version.

## Publish as the owner

**Step 1: push reviewed main and start a build.** Review the complete
history and the Intel macOS runtime before approving the commit. Use an
empty jj change above it, with no other editors. The following commands
are for fish, from the checkout root. Check that `origin` names
`unravel-team/denote-mono` on GitHub. Set `approved` to the reviewed full
SHA, not the name of a moving bookmark. Stop on any failure.

```fish
set approved FULL_REVIEWED_SHA
jj git fetch --remote origin
and test (jj log -r @- --no-graph -T commit_id) = "$approved"
and test -z "$(jj diff --summary)"
and git merge-base --is-ancestor (jj log -r 'main@origin' --no-graph -T commit_id) "$approved"
and jj bookmark set main -r "$approved"
and jj git push --remote origin --bookmark main
and test (gh api repos/unravel-team/denote-mono/commits/main --jq .sha) = "$approved"
and gh workflow run release.yml --repo unravel-team/denote-mono --ref main
```

This normal push makes the source available to the runners. It does not
publish a binary or create a tag. Record the run ID from the dispatch
URL or the Actions page. Wait for all four jobs in that run to succeed.

**Step 2: inspect the run and publish once.** Read the private owner
script `.agents/plans/release-next/publish-denote.fish`. It is not in a
public checkout. With fish, jj, git, gh (authenticated as the owner), jq,
git-cliff, and the local build tools available, run:

```fish
fish .agents/plans/release-next/publish-denote.fish RUN_ID
```

The script accepts an already pushed `main`, not divergent history. It requires an empty change above local `main`. It runs `make format`.
If files change, it stops. Otherwise it runs `make release` and checks
the hosted build:

1. Inspect the specified run, not the most recent successful run.
2. Require a successful run of `release.yml` in the intended repository
   whose `head_sha` equals the approved SHA. Require all four matrix jobs.
   Never select a run or release by recency, version alone, or branch name.
3. Download the four artifacts **from that run ID**, into separate
   directories. Each name is `denote-SHA-OS_ARCH`. Require exactly one
   archive per expected pair: darwin/arm64, darwin/amd64, linux/arm64,
   linux/amd64. Reject missing, duplicate or unexpected files.
4. Derive the version from the approved commit in a full checkout.
   Require each archive name to be `denote_VERSION_OS_ARCH.tar.gz` and its
   checksum file to name just that archive. Check each SHA-256, then
   write one sorted four-entry `SHA256SUMS`. Keep all archives unchanged.
   The checksums detect transfer mistakes. To establish their origin, check the repository, workflow, run ID and commit above.

Read the pending commits and release notes at the prompt. If you approve them, type the exact tag. The script refuses an existing local tag,
remote tag or GitHub release. It pushes the approved SHA to `main` and
the annotated tag in one non-forced atomic push. It then creates one release
with the four archives, the combined manifest and a corresponding-source
link. The staged files remain under `dist/publish.*` for inspection.

If the push or upload fails, inspect the remote refs and any draft or
public release before deciding how to recover. Do not rerun blindly,
move a published tag, or overwrite assets. For a published correction,
use a new version. After publication, run `denote update`, then
`denote --version` to check the installed release.
