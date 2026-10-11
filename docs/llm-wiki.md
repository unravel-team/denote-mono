# LLM wiki

Let an LLM agent distill your raw sources — files, URLs, PDFs — into an
interlinked wiki of Denote notes: how ingest, query, and lint work, how
re-runs resume instead of starting over, and how to keep a wiki per
client or project.

`denote llm-wiki` implements [Karpathy's LLM-wiki
pattern](https://gist.github.com/karpathy/442a6bf555914893e9891c11519de94f):
an LLM incrementally maintains a wiki of interlinked Denote notes
distilled from your raw sources. Sources stay immutable; the wiki
compounds. Every wiki note is a real Denote file with a sequence,
keywords, dense `denote:` cross-links, and a `## Sources` section linking
back to the sources it came from.

An LLM wiki has two top-level folders and one instructions file:

```
llm-wiki/
  AGENTS.md   the conventions the agent works by
  raw/        a copy of every ingested source, never edited
  wiki/       the Denote notes, plus index.md and log.md
```

`raw/` holds the original of each source: a text file verbatim, a PDF as
the PDF, a URL as the body that was fetched. Each copy is named the way
`denote rename FILE --front-matter none` names a file — a Denote name is
kept, anything else gains an identifier from its modification time and a
title from its name — and sits beside a `NAME.meta.edn` sidecar
recording where it came from, its kind, hash, and capture time. A PDF or
web page also gets `NAME.extracted.txt`, its plain text, which is what
the agent reads. Notes
link their sources relative to themselves (`../raw/NAME`), so the whole
folder can move between machines or be shared without breaking
provenance. A source you drop into `raw/` yourself is ingested in place.

`wiki/` is the Denote silo: `:path` in the config names the folder
holding both, and every `denote` command on that silo works on `wiki/`.
Two machine-maintained files live there: `index.md` (generated catalog —
never edit) and `log.md` (append-only history). `AGENTS.md` describes
the layout, the note conventions, and the commands; edit it to change
how the agent works in that wiki.

## The agent

Ingest, query, and `lint --deep` each run as a session of the
[pi coding agent](https://pi.dev), started in the wiki folder. pi picks
up `AGENTS.md` on its own, so a plain `pi` opened there follows the same
conventions. `denote` needs `pi` on the `PATH` (or `:tools :pi` in the
config) and uses whatever model pi is set up with; `:agent {:model
"provider/id"}` in the config or `--model` on the command line picks
another. See [configuration](configuration.md).

```sh
# index text files, HTTP/HTTPS URLs, and text-extractable PDFs;
# PDF ingest requires pdftotext (Poppler), and scanned PDFs need OCR first
denote llm-wiki ingest ~/notes/lecture-transcript.txt
denote llm-wiki ingest http://sunnyday.mit.edu/16.355/parnas-criteria.html
denote llm-wiki ingest ~/notes/paper.pdf
denote llm-wiki ingest chapter-1.md chapter-2.md chapter-3.md

# pipe a note query into an unattended batch ingest
denote find --print0 | xargs -0 denote llm-wiki ingest

# ask questions; --save files good answers back as wiki notes
denote llm-wiki query "How does X relate to Y?"
denote llm-wiki query "How does X relate to Y?" --save

# deterministic health checks; --fix repairs the fixable,
# --deep adds an advisory audit by the agent
denote llm-wiki lint
denote llm-wiki lint --fix
denote llm-wiki lint --deep
```

## Ingest

`denote` does the bookkeeping on either side of the session. Before pi
starts it fetches or reads the source, copies it into `raw/`, and
decides whether there is anything to do. After pi exits it reads off
which notes were created, changed, or deleted, regenerates `index.md`,
and appends the entry to `log.md`.

On a terminal, `ingest` opens pi interactively: you watch it read the
source and the notes it overlaps, steer it, ask for changes to what it
wrote, and quit pi when you are satisfied. When output is piped, or with
`--print`, pi runs unattended and its closing report is printed. Several
sources ingest one after another, each in its own session; all of them
are prepared up front, so a typo or a failed fetch costs nothing.

Inside the session the agent creates notes only through `denote`:

```sh
denote llm-wiki new --title "Attention" --keywords ml,transformers \
  --parent 3 --source raw/20260611T101500--paper.pdf --body-file body.md
```

`new` assigns the file name, identifier, and sequence and appends the
`## Sources` section; within an ingest `--source` defaults to the source
being ingested. Existing notes are edited in place with pi's own edit
tool.

The agent closes its work with `denote llm-wiki finish`. That command
regenerates the index and runs `lint`; if the session introduced any
problem — a broken link, an orphan, a note without a source — it lists
them and exits non-zero, and the agent fixes them and tries again.
Problems that were in the wiki before the session do not block it. When
the agent cannot cover the whole source it runs `denote llm-wiki finish
--remaining "what is left"` instead.

Every ingest writes a `status:` line to `log.md`: `complete` once
`finish` has passed, otherwise `incomplete` with the reason (handed off,
the agent never finished, or pi failed). An incomplete source makes the
command exit non-zero. Re-running the same command continues it: pi
resumes the same session, recorded in the log as `session:`, and is told
which notes already came from that source and what the handoff note
said. Pass `--fresh` to ignore the history and start a new session.

Ingestion is idempotent: each entry records a hash of the source text. A
source whose latest entry is `complete` and whose hash is unchanged is
skipped without starting pi, so re-running a whole batch only costs
anything for the sources that are new, changed, or unfinished. A changed
source is copied into `raw/` again: under a new name when the name
derives from its modification time, replacing its earlier copy when it
has a Denote name of its own.

## Query and audit

`query` and `lint --deep` run pi without its edit and write tools and
print the reply; `--interactive` opens a session instead, for a
question that needs follow-ups. `query --save` files the printed answer
as a note under the first note it cites.

## Notes you write yourself

`lint` expects every note to link a source. A note you wrote by hand
has none, so say so in its Sources section and lint accepts it:

```markdown
## Sources

- Written by hand.
```

## A wiki per client or project

Give every client, and every project you want to track on its own, a
wiki of its own:

```sh
denote silo new acme --path ~/Documents/wikis/acme --llm-wiki
denote llm-wiki ingest ~/Downloads/acme-kickoff.pdf --silo acme
denote llm-wiki query "What did we promise for Q3?" --silo acme
```

`silo new` adds the silo to the config file — leaving the rest of the
file as you wrote it — and creates `raw/`, `wiki/`, and `AGENTS.md`.
Each wiki is one folder with its own sources, index, and log, so it can
be shared, archived, or deleted without touching the others.

A session writes to exactly one wiki. What it may *read* depends on the
wiki:

- The default wiki (`:default-llm-wiki-silo`) is the hub. An ingest into
  it is told about every other configured silo and may read them to
  connect the source to work recorded there.
- Every other wiki is ingested in isolation, so one client's material
  does not seep into another's notes.
- `query` and `lint --deep` may read every silo from any wiki; nothing
  is written.

So cross-cutting observations collect in the hub, and a client wiki
contains only that client. `denote:` links resolve inside one wiki; a
connection to another silo is written as prose naming the silo and the
note, until cross-silo links exist.

This separation is an instruction to the agent, not a sandbox: pi runs
with your permissions and can read any file you can. Run pi in a
container if a client's material must be kept from the model
altogether.

## Upgrading an older wiki

A wiki created before the `raw/`–`wiki/` split keeps its notes at the top
of the folder, and `denote llm-wiki` refuses to run on it rather than
start a second, empty wiki. Move the notes, `index.md`, and `log.md`
into a `wiki/` subfolder and delete `wiki-schema.md`; `denote llm-wiki
lint --fix` then writes `AGENTS.md`. Existing `file:` source links keep
working and can be repointed at copies in `raw/` at your own pace.
