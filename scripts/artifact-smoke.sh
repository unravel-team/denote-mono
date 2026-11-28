#!/usr/bin/env bash
# Exercise the unpacked program, not the build tree or an installed denote.
set -euo pipefail
bin=$1
version=$2
work=$(mktemp -d "$(dirname "$bin")/smoke.XXXXXXXX")
trap 'rm -rf "$work"' EXIT
mkdir "$work/home"
run() { env -i DENOTE_NO_UPDATE_CHECK=1 HOME="$work/home" XDG_CONFIG_HOME="$work/home/config" PATH="$PATH" "$bin" "$@"; }
actual=$(run --version)
[[ $actual == "denote $version" ]] || { echo "Expected denote $version, got $actual" >&2; exit 1; }
run init --path "$work/notes" --llm-wiki-path "$work/wiki"
run --root "$work/notes" new --title "Archive smoke"
found=$(run --root "$work/notes" find archive-smoke)
[[ $found == *archive-smoke* ]]
run --root "$work/wiki" llm-wiki index
test -s "$work/wiki/wiki/index.md"
