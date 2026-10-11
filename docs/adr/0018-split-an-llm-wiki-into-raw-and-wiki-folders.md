# 18. Split an LLM wiki into raw and wiki folders

Date: 2026-10-11

[<- Prev](0017-structure-user-docs-as-a-readme-index-over-self-contained-guides.md) | [Next ->](0019-run-the-llm-wiki-agent-as-a-pi-session.md)

## Status

Accepted

## Context

An LLM wiki was a single flat silo: notes, `index.md`, `log.md`, and
`wiki-schema.md` side by side, with every note's `## Sources` section
linking the ingested source by absolute `file:` path or by URL. The
sources themselves stayed wherever they happened to be. In a wiki used
for a few months that meant provenance scattered over a dozen
directories, links that only resolved on one machine, sources that had
since been moved or deleted, and URL ingests of which nothing survived
but a hash. The wiki could not be synced, shared, or audited as a unit.

## Decision

We will give every LLM wiki two top-level folders. `raw/` receives a
copy of each ingested source in its original form — a text file
verbatim, a PDF as the PDF, a URL as the fetched body. `wiki/` holds the
Denote notes and the three machine-maintained files, and is what the
silo's `:path` resolves to for every command; the configured path names
the folder holding both.

The copy is staged outside the wiki, named by the rename component
exactly as `denote rename FILE --front-matter none` would, and moved
into `raw/`: an existing Denote name survives, any other name gains an
identifier from the file's modification time, and the content is never
rewritten. A `NAME.meta.edn` sidecar records origin, kind, hash, and
capture time. Notes link sources relative to themselves
(`../raw/NAME`); `log.md` keeps the origin as the identity that drives
skip and resume, and gains a `raw:` line. An unchanged source reuses its
copy; a source already inside `raw/` is used in place.

A flat wiki is refused with a message naming the fix. No migration
command ships.

## Consequences

Positive: a wiki is self-contained and portable — provenance survives
the loss of the original and a move to another machine, and `lint` can
verify every source link against files it owns.

Negative: this is a breaking change for existing wikis, which must move
their notes into `wiki/` by hand; ingested sources are stored twice
when the original is kept; and a Denote-named source that changes
replaces its earlier copy, leaving older versions to version control.

Neutral: `file:` and URL links written before the split remain valid
source links, so a wiki can be repointed at `raw/` incrementally; a
saved answer now cites the notes it drew on as `denote:` links rather
than as file paths.
