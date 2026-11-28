# Usage

The full guide to every day-to-day command: creating, finding,
searching, linking, renaming, sequencing, and managing silos. The LLM
wiki has [its own guide](llm-wiki.md).

Every command accepts the global options `--silo NAME`, `--root PATH`,
and `--config PATH` — before or after the command name, so
`denote find --silo work` and `denote --silo work find` are equivalent
(the value after the command wins when both are given) — and answers
`--help` with its own usage and option list:

```sh
denote find --help
denote seq --help
```

`denote help config|silos|links|sequences` prints a short explainer on
each topic; `denote help COMMAND` is the same as `COMMAND --help`.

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
version                   Print the installed version
skill show                Print the agent guide
skill setup|status|remove Install, inspect or remove the loader (--project | --target PATH)
silo list|path [NAME]|doctor|new NAME --path DIR
config show|path          Effective config (--json) / config file location
doctor                    Health-check config, silos, tools, editor (--fix)
completions bash|zsh|fish
help [TOPIC]              Topics: config, silos, links, sequences
```

Exit codes: `0` success, `1` failure, `2` usage, `3` validation,
`4` collision, `5` external tool failure, `6` no match.

Safety defaults: note creation and rename support `--dry-run`. Batch filename mutations
print their plan and require `--yes`; destination collisions are detected
before anything moves. Identifier renames refuse to break backlinks by default.
Paths resolved through a silo must stay inside it.
Wiki writes are immediate and have no dry-run option.
Denote never calls a model.

## Create notes

```sh
denote new --title "My first note" --keyword demo --keyword clojure
denote new --title "Second note" --type markdown-yaml
denote new --title "Draft" --dry-run        # print the path, create nothing
```

Identifiers are timestamps, unique per silo; front matter is generated to
match the file type (`org`, `markdown-yaml`, `markdown-toml`, `text`).

## Find notes

```sh
denote find                       # everything in the silo
denote find first                 # free-text match on the filename
denote find --keyword clojure --sort modified
denote find --json | jq .         # JSON-lines for scripting
denote find --print0 | xargs -0 ls -l
```

Filters: `--match REGEX --keyword KW --signature SIG --title REGEX
--id ID`; sort keys: `identifier title keywords signature modified
random`. Result paths are absolute by default, which other
commands can consume from any directory. On a terminal with fzf installed
the results open in fzf: Enter opens the selection in `$EDITOR`, Ctrl-P
prints it. Piped or `--json/--edn/--print0` output is always plain.

## Search note contents

```sh
denote grep "regex"               # rg-accelerated when rg is installed
```

Prints `path:line:text` matches; on a terminal the same fzf selection
applies (Enter opens the matched files, Ctrl-P prints the lines).

## Links between notes

Notes link to each other by identifier — `[[denote:ID][text]]` in org,
`[text](denote:ID)` in markdown:

```sh
denote links FILE_OR_ID           # outgoing links of a note
denote backlinks FILE_OR_ID       # notes pointing at it
```

## Rename

`rename` works on **any** file, inside a silo or not — it denote-ifies
the name in place and keeps front matter in sync:

```sh
denote rename note.txt --title "Scratch"            # => <ID>--scratch.txt
denote rename FILE --title "Renamed" --dry-run      # plan first
denote rename FILE --keyword ""                     # empty string removes
denote rename FILE --front-matter none              # filename only
```

Without `--title`, a plain filename's stem becomes its title. For a
partly Denote-formatted name, recognized identifiers, signatures, and
keywords stay separate: `plain__inprogress.org` becomes
`<ID>--plain__inprogress.org`, not `<ID>--plain-inprogress__inprogress.org`.
An existing Denote name with no title stays title-less.

Renaming a note's identifier refuses to break existing backlinks unless
you pass `--break-links` (the guard applies only inside a configured
silo).

## Folgezettel sequences

Sequence signatures (`1`, `1=1`, `1=2=1`, ...) order notes into a tree:
children refine their parents.

```sh
denote seq new parent --title "Project X"           # => 1
denote seq new child 1 --title "Design"             # => 1=1
denote seq new sibling 1=1 --title "Planning"       # => 1=2
denote seq next child 1                             # print the next free slot
denote seq list [SEQ] [--depth N]                   # flat listing
denote seq tree [SEQ] [--depth N]                   # indented tree
denote seq reparent FILE PARENT-FILE [--recursive]  # move under a parent note
denote seq convert FILE... --to alphanumeric        # change scheme
denote seq as-parent FILE                           # give a note a new top-level seq
```

Schemes: `numeric` (default), `alphanumeric`, `alphanumeric-delimited`.
Batch mutations print their plan and require `--yes`.

`reparent` takes exactly two file paths, not a raw sequence number. Both
files must be in the selected silo. The parent must be an existing Denote
file with a valid sequence signature; the source may have no signature.
The source receives the next free child sequence under that parent.
Paths are relative to the current working directory, or absolute.

For example, from your notes directory:

```sh
denote seq reparent \
  20260924T093335--understanding-harbor-for-evals-and-rl.md \
  20260903T174127==60--threads-to-unravel__llm_projects_structure.org \
  --dry-run
```

This plans a signature such as `60=1` (or the next available child).
Replace `--dry-run` with `--yes` to apply. Without `--recursive`, only the
source note is renamed. With `--recursive`, its sequenced descendants
are renamed too, preserving their relative sequence suffixes. A note
cannot be reparented under itself or one of its descendants.

## Silos

```sh
denote silo list                  # name and path of every silo
denote silo path [NAME]           # print one path (default silo if omitted)
denote silo doctor                # check that the directories exist
denote silo new NAME --path DIR   # add a silo to the config and create it
                                  # (--llm-wiki makes it an LLM wiki)
```

Silos are configured in `config.edn` — see [configuration](configuration.md)
for how they are defined and selected.
