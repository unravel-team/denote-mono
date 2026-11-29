# Denote

Keep notes in plain files that you can edit, search, and share without a database.
Denote gives each note a stable identifier so links survive title changes.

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

The installer checks the release checksum and installs `~/.local/bin/denote`.
Native releases support Apple Silicon and Linux (arm64 or amd64).
Add `~/.local/bin` to your `PATH`. See [Installation](docs/installation.md)
for supported platforms, manual downloads, and shell completions.

## Create your first note

A **silo** is a named directory of notes. Create one, write a note, then find it by keyword:

```sh
denote init --path ~/Documents/notes --name notes
denote new --title "My first note" --keyword demo
denote find --keyword demo
```

Open the returned file in your editor. The [quickstart](docs/quickstart.md)
shows how to link notes and search their contents.

## Give your agent the guide

```sh
denote skill setup
denote skill show
```

`setup` installs a small file that points your agent to the guide. `show`
prints the instructions from your installed version. Denote does not call a model.

## Keep a team wiki

Give each project its own wiki. In a directory your team shares, Denote keeps
copies of sources in `raw/` and editable notes in `wiki/`. For example:

```sh
denote silo new research --path ~/Documents/research --llm-wiki
denote --silo research llm-wiki start /absolute/path/to/source.md
```

Replace the example path with a real source. Give the returned run ID to
your agent. Ask it to read the source, update the notes, and finish the run.
The [wiki guide](docs/llm-wiki.md) covers handoffs, citations, and review.

## Update

```sh
denote update --check
denote update
```

## Guides

- [Command reference and examples](docs/usage.md)
- [Configuration and silos](docs/configuration.md)
- [Development and workspace layout](docs/development.md)
- [Release procedure](docs/release.md)
- [Architecture](docs/architecture/README.md) and [decisions](docs/adr/README.md)

## License

Copyright (C) 2026 Unravel.tech, Vedang Manerikar

Denote uses the GNU General Public License, version 3 or later
(`GPL-3.0-or-later`). See [LICENSE](LICENSE) for the full terms.
