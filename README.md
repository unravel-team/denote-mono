# denote

A command-line note manager, ported from the Emacs
[Denote](https://protesilaos.com/emacs/denote) package. It keeps every
note in a plain file with a predictable, descriptive name:

```text
20240101T000000==1=2--my-note__topic_project.org
\_____________/  \_/  \_____/  \___________/
   identifier    seq    title     keywords
```

Because all metadata lives in the filename, your notes need no database
and compose with ordinary Unix tools: list, filter, search, create,
rename, organize into Folgezettel hierarchies, and maintain an
LLM-curated wiki — all from the shell.

New here? The **[5-minute quickstart](docs/quickstart.md)** takes you
from install to linked, searchable notes.

## Documentation

- [Quickstart](docs/quickstart.md) — five minutes to linked, searchable notes.
- [Installation](docs/installation.md) — release downloads, building from source, runtime tools, shell completions.
- [Configuration](docs/configuration.md) — `denote init`, the configuration file and silo selection.
- [Usage](docs/usage.md) — every command in depth, with examples.
- [LLM wiki](docs/llm-wiki.md) — your agent maintains a source-backed wiki through deterministic commands.
- [Development](docs/development.md) — make targets, Polylith layout, Emacs Denote compatibility.
- [Architecture decisions](docs/adr/README.md) — the ADR log.
- [Architecture review](docs/architecture/README.md) — diagrams and the detailed implemented design.

## Installation

```sh
sh -c '
  set -eu
  f=$(mktemp)
  cleanup() { rm -f "$f"; }
  trap cleanup 0
  trap "exit 1" HUP INT TERM
  curl --disable --fail --silent --show-error --location --proto "=https" --proto-redir "=https" \
    --output "$f" https://raw.githubusercontent.com/unravel-team/denote-mono/main/install.sh
  sh "$f"
'
```

The script verifies the release checksum and installs `~/.local/bin/denote`.
Run `denote skill setup` to install the agent guide. To check for a newer
release, run `denote update --check`; to install it, run `denote update`.
See [Installation](docs/installation.md) for exact versions and optional tools.

## Configuration

```sh
denote init --path ~/Documents/notes --name notes
```

`denote init` writes `~/.config/denote-mono/config.edn`, creates the
notes directory, and documents every other setting as commented-out
defaults. The full configuration and silo selection are
in [docs/configuration.md](docs/configuration.md).

## Usage

```sh
denote new --title "My first note" --keyword demo --keyword clojure
denote find --keyword clojure --sort modified
denote grep "regex"
denote seq tree
denote skill show
denote llm-wiki start ~/notes/paper.pdf
denote llm-wiki status --run RUN_ID
```

Every command is covered in [docs/usage.md](docs/usage.md); the LLM wiki
has [its own guide](docs/llm-wiki.md).

## Command reference

```text
denote [--silo NAME] [--root PATH] [--config PATH] COMMAND [OPTIONS]
denote --version | version    Print the tool version
denote COMMAND --help         Per-command usage and options

update           Check or install a native release (--check | vX.Y.Z)
init             First-run setup: config file + notes directory
                 (--path --name --llm-wiki-path --print --force)
find [QUERY]     Find notes (--match --keyword --signature --title --id;
                 --sort identifier|title|keywords|signature|modified|random;
                 output: --json --edn --print0)
grep QUERY       Regex search of note contents
backlinks ID|F   Notes linking to the given note
links FILE_OR_ID Outgoing denote: links of a note
new              Create a note (--title --keyword... --signature --id
                 --date --type --subdir --dry-run --reuse-empty)
rename FILE      Rename any file into Denote form (--title --keyword
                 --signature --id --date; empty string removes a component;
                 --front-matter sync|update-existing|add|none;
                 --break-links overrides the backlink guard; --dry-run)
seq next parent|child SEQ|sibling SEQ
seq new parent|child SEQ|sibling SEQ [new options]
seq list|tree [SEQ] [--depth N]
seq convert FILE... --to SCHEME [--dry-run --yes]
seq reparent FILE PARENT-FILE [--recursive --dry-run --yes]
seq as-parent FILE
llm-wiki start SOURCE     Preserve a source and open an ingest record
llm-wiki status           Inspect the record (--run ID)
llm-wiki read FILE_OR_ID  Read preserved text or a note
llm-wiki new|update       Write notes (--body-file --source --run)
llm-wiki link NOTE        Link to an existing note (--to ID)
llm-wiki finish           Close the record (--run ID --remaining TEXT)
llm-wiki history SOURCE  Inspect prior ingest evidence
llm-wiki index|log        Maintain machine-owned files
llm-wiki lint             Structural checks (--fix)
skill show|setup          Agent guide / install loader (--target PATH)
silo list|path [NAME]|doctor|new NAME --path DIR
config show|path          Effective config (--json) / config file location
doctor                    Health-check config, silos, tools, editor (--fix)
completions bash|zsh|fish
help [TOPIC]              Topics: config, silos, links, sequences
```

Global options `--silo`, `--root`, and `--config` are accepted before
or after the command; the value after the command wins.

Exit codes: `0` success, `1` failure, `2` usage, `3` validation,
`4` collision, `5` external tool failure, `6` no match.

Safety defaults: note creation and rename support `--dry-run`. Batch filename mutations
print their plan and require `--yes`; destination collisions are detected
before anything moves. Identifier renames refuse to break backlinks by default.
Paths resolved through a silo must stay inside it.
Wiki writes are immediate and have no dry-run option.
Denote never calls a model.

## Agent setup

Run `denote skill show` to read the agent guide. Run `denote skill setup`
to install a small file that directs your agent to that guide. Use
`denote skill setup --target PATH` if your agent looks for skills elsewhere.
See the [LLM wiki guide](docs/llm-wiki.md) for the full workflow.

## Try it out

The [quickstart](docs/quickstart.md) walks through the full flow. For a
self-contained smoke test that touches nothing in your home directory,
point `--config` at a throwaway silo in `/tmp`:

```sh
denote init --config /tmp/denote-demo/config.edn --path /tmp/denote-demo/notes
alias d='denote --config /tmp/denote-demo/config.edn'

d new --title "My first note" --keyword demo --keyword clojure
d find
d find --keyword clojure
d grep "title"
d seq new parent --title "Project X"
d seq new child 1 --title "Design"
d seq tree
d rename /tmp/denote-demo/notes/<file>.org --title "Renamed" --dry-run
d doctor
```

## Development

```text
make test       # unit tests via cognitect test-runner (all bricks)
make check      # tagref + clj-kondo + zprint
make format     # zprint, in place
make build      # check + uberjar
make native     # uberjar + GraalVM native binary
make repl       # REPL with all components on the classpath
make test-poly  # tests via the Polylith tool (per-brick isolation)
```

Workspace layout, component list, and the Emacs Denote compatibility
contract are in [docs/development.md](docs/development.md).

## License

Copyright (C) 2026 Unravel.tech, Vedang Manerikar

Denote uses the GNU General Public License, version 3 or later
(`GPL-3.0-or-later`). See [LICENSE](LICENSE) for the full terms.
