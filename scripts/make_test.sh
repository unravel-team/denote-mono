#!/bin/sh
# Run real local maintenance recipes in an isolated miniature checkout.
set -eu
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
cp Makefile "$work/"
cd "$work"
mkdir -p projects/denote-cli/target bin .cpcache
printf 'fixture\n' > projects/denote-cli/target/denote
touch bin/keep .cpcache/entry
make -s -o native install BINDIR=bin
cmp projects/denote-cli/target/denote bin/denote
test -x bin/denote
make -s uninstall BINDIR=bin
test ! -e bin/denote
test -f bin/keep
make -s clean-cache
test ! -e .cpcache
ln -s bin .cpcache
if make -s clean-cache 2>/dev/null; then exit 1; fi
test -f bin/keep
