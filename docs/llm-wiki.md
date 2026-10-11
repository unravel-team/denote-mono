# LLM wiki

Let an LLM distill your raw sources — files, URLs, PDFs — into an
interlinked wiki of Denote notes: how ingest, query, and lint work, and
how re-runs resume cheaply instead of starting over.

`denote llm-wiki` implements [Karpathy's LLM-wiki
pattern](https://gist.github.com/karpathy/442a6bf555914893e9891c11519de94f):
an LLM incrementally maintains a wiki of interlinked Denote notes
distilled from your raw sources. Sources stay immutable; the wiki
compounds. Every wiki note is a real Denote file with a sequence,
keywords, dense `denote:` cross-links, and a `## Sources` section linking
back to the sources it came from.

An LLM wiki has two top-level folders:

```
llm-wiki/
  raw/    a copy of every ingested source, never edited
  wiki/   the Denote notes, plus index.md, log.md, and wiki-schema.md
```

`raw/` holds the original of each source: a text file verbatim, a PDF as
the PDF, a URL as the body that was fetched. Each copy is named the way
`denote rename FILE --front-matter none` names a file — a Denote name is
kept, anything else gains an identifier from its modification time and a
title from its name — and sits beside a `NAME.meta.edn` sidecar
recording where it came from, its kind, hash, and capture time. Notes
link their sources relative to themselves (`../raw/NAME`), so the whole
folder can move between machines or be shared without breaking
provenance. A source you drop into `raw/` yourself is ingested in place.

`wiki/` is the Denote silo: `:path` in the config names the folder
holding both, and every `denote` command on that silo works on `wiki/`.
Three machine-maintained files live there: `index.md` (generated
catalog — never edit), `log.md` (append-only history), and
`wiki-schema.md` (the conventions fed to the model).

To set up a wiki silo and the `:llm` provider map, see
[configuration](configuration.md).

```sh
export ANTHROPIC_API_KEY=...      # or configure :llm in config.edn

# index text files, HTTP/HTTPS URLs, and text-extractable PDFs;
# PDF ingest requires pdftotext (Poppler), and scanned PDFs need OCR first
denote llm-wiki ingest ~/notes/lecture-transcript.txt
denote llm-wiki ingest http://sunnyday.mit.edu/16.355/parnas-criteria.html
denote llm-wiki ingest ~/notes/paper.pdf
denote llm-wiki ingest chapter-1.md chapter-2.md chapter-3.md

# pipe a note query into a batch ingest
denote find --print0 | xargs -0 denote llm-wiki ingest

# ask questions; --save files good answers back as wiki notes
denote llm-wiki query "How does X relate to Y?"
denote llm-wiki query "How does X relate to Y?" --save

# deterministic health checks; --fix repairs the fixable,
# --deep adds an advisory LLM audit
denote llm-wiki lint
denote llm-wiki lint --fix
denote llm-wiki lint --deep
```

Several sources ingest sequentially, each through its own conversation;
all files/URLs are prepared up front, so a typo or failed fetch costs no
API calls. With more than one source the report labels each block with its source, and
the run exits non-zero if any source was left incomplete — re-run the
command and the finished sources are cheap no-ops while the unfinished
ones resume. `ingest` narrates its progress to stderr as the model works
(`round 2: creating note: ...`) whenever stderr is a terminal — also in
the middle of a pipeline such as `xargs`, where stdin is redirected;
stdout stays clean for the final report. `--model` and `--max-rounds`
override the configured values per run.

Ingestion is resumable. Every ingest writes a `status:` line to `log.md`
(`complete`, or `incomplete (max-rounds after N)`); when a run exhausts
its round budget, the model is asked for a one-line *handoff note*
describing the remaining work, which is logged too. Re-running the same
`ingest` command then continues instead of starting over: the prompt
tells the model which pages already exist from that source and what the
handoff note said. Pass `--fresh` to ignore the history and ingest from
scratch.

Ingestion is also idempotent: each entry records a hash of the prepared
source text; local files also record mtime for legacy compatibility. A
source whose latest entry is `complete` and whose hash is unchanged is
skipped without any LLM call. Re-running a whole batch therefore only
costs API calls for the sources that are new, changed, or unfinished.
(Entries written before mtimes were recorded skip when the file provably
predates the entry's day.) `--fresh` overrides the skip too. A changed
source is copied into `raw/` again: under a new name when the name
derives from its modification time, replacing its earlier copy when it
has a Denote name of its own. The model works through a constrained tool loop: it can list, read,
search, create, and update wiki notes, but filenames, identifiers, and
sequence numbers are always assigned by denote itself, and
`index.md`/`log.md` are off-limits to it (ADR 12).

A wiki created before the `raw/`–`wiki/` split keeps its notes at the top
of the folder, and `denote llm-wiki` refuses to run on it rather than
start a second, empty wiki. Move the notes, `index.md`, `log.md`, and
`wiki-schema.md` into a `wiki/` subfolder to carry on; existing `file:`
source links keep working and can be repointed at copies in `raw/` at
your own pace.
