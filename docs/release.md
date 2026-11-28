# Build release archives

Use a clean checkout with full Git history. In a colocated jj workspace,
leave an empty change directly above the commit to build. Run `make format`
before committing. Provision the Clojure CLI and Oracle GraalVM versions
printed by `bash scripts/release-tools.sh cli` and
`bash scripts/release-tools.sh graal`. The GraalVM distribution supplies
both the JDK and Native Image. Set `GRAALVM_HOME` to that JDK if it is not
in the usual local macOS bundle directory. The build also requires the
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
the last compatible GraalVM patch; see [ADR 0010](adr/0010-distribute-as-a-graalvm-native-image-with-build-time-clojure-initialization.md)
before approving that runtime for distribution.

## Owner handoff (design, not a publishing command)

1. Choose the full approved commit SHA. Dispatch **Build native archives**
   on a ref pointing at it. Record the workflow run ID. Do not create a tag.
2. Require a successful run of `release.yml` in the intended repository
   whose `head_sha` equals the approved SHA. Require all four matrix jobs.
   Never select a run or release by recency, version alone, or branch name.
3. Download the four artifacts **from that run ID**, into separate
   directories. Each name is `denote-SHA-OS_ARCH`. Require exactly one
   archive per expected pair: darwin/arm64, darwin/amd64, linux/arm64,
   linux/amd64. Reject missing, duplicate or unexpected files.
4. Derive the version from the approved commit in a full checkout.
   Require each archive name to be `denote_VERSION_OS_ARCH.tar.gz` and its
   checksum file to name just that archive. Verify each SHA-256, then
   write one sorted four-entry `SHA256SUMS`. Keep all archives unchanged.
   The checksums detect transfer mistakes; trust in their origin depends
   on verifying the repository, workflow, run ID and commit above.
