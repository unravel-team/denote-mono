# Configuration

Without a config file, notes use `~/Documents/notes`. Reading or previewing a note does not create this directory. Writing the first note creates it. This default does not select a wiki.

For scripts, `version`, `skill status`, `config show`, and `find` accept `--json-envelope`. On success they print one JSON object with `status` set to `ok` and the result in `data`. Errors keep their usual exit code and text on stderr. `find --json` still prints one note per line. `config show --json` still prints the config object itself.

How to set up the config file — with `denote init` or by hand — plus the
silo selection for each command and where
to look when something is off.

The fastest way to a working setup is `denote init`: it writes
`$XDG_CONFIG_HOME/denote-mono/config.edn` (defaults to
`~/.config/denote-mono/config.edn`), creates your notes directory, and
documents every other setting as commented-out defaults inside the file.
On a terminal it prompts for the details; in scripts pass them as flags:

```sh
denote init --path ~/Documents/notes --name notes
denote init --path ~/Documents/notes --llm-wiki-path ~/Documents/llm-wiki
denote init --path ~/Documents/notes --print   # preview without writing
denote init --path ~/Documents/notes --force   # overwrite an existing config
```

Or write the file yourself. A minimal config names your note
directories ("silos"):

```clojure
{:default-silo :notes
 :silos {:notes {:path "~/Documents/notes"}
         :work {:path "~/work/notes"}}}
```

To use the [LLM wiki](llm-wiki.md), flag one or more silos with
`:llm-wiki true` and pick a default:

```clojure
{:default-silo :notes
 :default-llm-wiki-silo :wiki
 :silos {:notes {:path "~/Documents/notes"}
         :work {:path "~/work/notes"}
         :wiki {:path "~/Documents/llm-wiki" :llm-wiki true}}}
```

Denote has no model, provider, credential, or agent-launch configuration.
Your calling agent supplies the reasoning. Run `denote skill show` for its workflow.

`denote silo new NAME --path DIR [--llm-wiki]` adds a silo to this file
and creates its directory. It edits the file in place and keeps your
comments and layout.

An LLM wiki's `:path` is the folder holding its two halves: the notes
in `wiki/` and a copy of every ingested source in `raw/`. `denote init
--llm-wiki-path` creates both, and `denote silo path wiki` prints the
notes folder.

Everything else has sensible defaults: filename component order, keyword
sorting, default file type, exclusion regexes, front-matter behavior,
sequence scheme, and external tool argv vectors. Run `denote config
show` to see the effective config, defaults included (`denote config
path` prints the file's location).

Silo selection for a command: `--silo NAME`, then `--root PATH`, then the
silo containing the current directory, then `:default-silo`. The
`llm-wiki` commands resolve the same way but only among silos flagged
`:llm-wiki true`, falling back to `:default-llm-wiki-silo`.

If something doesn't work, run `denote doctor`: it checks the config
file, silo directories, external tools, and editor.
`denote doctor --fix` creates missing silo directories.
