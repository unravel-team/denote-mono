# Development

The make targets, the Polylith workspace layout, and the Emacs Denote
compatibility contract.

```text
make test       # version checks, offline install tests, unit tests for all bricks
make check      # tagref, clj-kondo, zprint, and reflection checks
make format     # zprint, in place
make build      # check + uberjar
make native     # uberjar + GraalVM native binary
make repl       # REPL with all components on the classpath
make test-poly  # tests via the Polylith tool (per-brick isolation)
```

The repository is a [Polylith](https://polylith.gitbook.io/) workspace:

- `components/` — one directory per component, each with `deps.edn`,
  `src/denote_mono/<name>/{interface,core}.clj`, and `test/`. Components:
  `slug`, `filename`, `file_type`, `front_matter`, `filesystem`,
  `process`, `config`, `silo`, `editor`, `search`, `rename`, `note`,
  `sequence`, `llm_wiki` (deterministic wiki bookkeeping), and `skill`
  (live agent guide and safe loader setup).
  Cross-component calls go through `interface` namespaces only.
- `bases/cli` — argument parsing and rendering; all domain logic lives in
  components.
- `projects/denote-cli` — the deployable artifact (`:uberjar` alias).

Run a single component's tests:

```sh
clojure -M:dev:test -d components/sequence/test
```

Compatibility with Emacs Denote is pinned by tests ported from
`denote-test.el` and `denote-sequence-test.el` (sluggification, filename
grammar, front-matter formats, sequence arithmetic). If you change
behavior in `slug`, `filename`, `file_type`, `front_matter`, or
`sequence`, those fixtures are the contract.

## Versioning

`VERSION` holds only the major.minor release line, currently `1.2`.
`scripts/version.sh build-version` adds the count from `git rev-list --count HEAD`.
In a colocated jj checkout, Git HEAD is the parent of the working change.
Local edits add no suffix. `build.clj` embeds this full version in the jar
and native binary, so `denote --version` prints `denote 1.2.N` without Git
or application configuration at runtime.

Without Git metadata, a HEAD commit, or complete history, packaging fails.
It also refuses to count an enclosing repository.
`make current-version` uses the same resolver.
If the count is unavailable, it reports `1.2.0-unknown`. Source runs without the embedded resource
still report `denote dev`. `make release-minor` and `make release-major`
update `VERSION` and retain their existing local jj commit workflow.

`make test-version` tests the resolver with temporary repositories and source
folders. It covers exact counts, detached HEAD, local edits, missing objects,
shallow history, enclosing repositories, and invalid release metadata.
These rules update the version format and history assumptions in
[ADR 11](adr/0011-compute-the-version-at-build-time-and-embed-it-as-a-resource.md).
The resource format and native-image inclusion mechanism stay unchanged.

See [Release](release.md) for `make release`, `make release-notes`, and publication.

Architecture decisions are recorded in [adr](adr/README.md).
