#!/usr/bin/env bash
# Exercise the real resolver in disposable repositories, without user Git config.
set -Eeu -o pipefail
root=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd -P)
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
export GIT_CONFIG_NOSYSTEM=1 GIT_CONFIG_GLOBAL=/dev/null
export GIT_AUTHOR_NAME='Version test' GIT_AUTHOR_EMAIL=version@example.invalid
export GIT_COMMITTER_NAME=$GIT_AUTHOR_NAME GIT_COMMITTER_EMAIL=$GIT_AUTHOR_EMAIL
unset GIT_DIR GIT_WORK_TREE GIT_INDEX_FILE GIT_OBJECT_DIRECTORY GIT_ALTERNATE_OBJECT_DIRECTORIES

fixture() {
  mkdir -p "$1/scripts"
  cp "$root/scripts/version.sh" "$1/scripts/"
  printf '1.1\n' > "$1/VERSION"
}
expect() {
  local actual
  actual=$(bash "$1/scripts/version.sh" "$2")
  [[ $actual == "$3" ]] || { echo "Expected $3, got $actual" >&2; exit 1; }
}
reject_build() {
  if bash "$1/scripts/version.sh" build-version >"$tmp/out" 2>"$tmp/err"; then
    echo "Build unexpectedly accepted $1" >&2
    exit 1
  fi
  grep -q 'Build requires full Git history' "$tmp/err"
  expect "$1" version 1.1.0-unknown
}

repo="$tmp/repo"
fixture "$repo"
reject_build "$repo"
git -C "$repo" init -q
reject_build "$repo"
git -C "$repo" add .
git -C "$repo" -c commit.gpgsign=false commit -qm first
expect "$repo" build-version 1.1.1
git -C "$repo" -c commit.gpgsign=false commit --allow-empty -qm second
expect "$repo" build-version 1.1.2
git -C "$repo" checkout --detach -q
printf 'dirty\n' > "$repo/untracked"
expect "$repo" build-version 1.1.2

# A source archive inside another repository must not count its parent's history.
fixture "$repo/archive"
reject_build "$repo/archive"
git clone -q --depth 1 "file://$repo" "$tmp/shallow"
reject_build "$tmp/shallow"

# Missing objects must fail, rather than yielding a partial commit count.
cp -R "$repo" "$tmp/broken"
parent=$(git -C "$tmp/broken" rev-parse HEAD^)
rm "$tmp/broken/.git/objects/${parent:0:2}/${parent:2}"
reject_build "$tmp/broken"

for invalid in 1.1.0 v1.1 01.1 ''; do
  printf '%s\n' "$invalid" > "$repo/VERSION"
  if bash "$repo/scripts/version.sh" version >"$tmp/out" 2>"$tmp/err"; then
    echo "Accepted invalid VERSION: $invalid" >&2
    exit 1
  fi
  grep -q 'VERSION must contain major.minor' "$tmp/err"
done
echo 'Version resolver tests passed.'
