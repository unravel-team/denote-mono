#!/usr/bin/env bash
# Verify an unmerged gh run download; stage only the five public assets.
set -euo pipefail
fail() { echo "$*" >&2; exit 1; }
[[ $# == 4 ]] || fail 'usage: verify-release-archives.sh SHA VERSION DOWNLOAD_DIR NEW_ASSET_DIR'
sha=$1 version=$2 source=$3 dest=$4
[[ $sha =~ ^[0-9a-f]{40}$ && $version =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || fail 'Invalid release identity.'
shopt -s dotglob nullglob
entries=("$source"/*)
[[ ${#entries[@]} == 4 ]] || fail 'Expected exactly four workflow artifacts.'
mkdir "$dest"
for target in darwin_amd64 darwin_arm64 linux_amd64 linux_arm64; do
  dir="$source/denote-$sha-$target"
  name="denote_${version}_${target}.tar.gz"
  entries=("$dir"/*)
  [[ -d $dir && ! -L $dir && ${#entries[@]} == 2 ]] || fail "Missing or unexpected files for $target."
  for file in "$dir/$name" "$dir/SHA256SUMS"; do
    [[ -s $file && -f $file && ! -L $file ]] || fail "Missing regular file: $file"
  done
  cp "$dir/$name" "$dest/$name"
  # Compare the entire manifest, including the expected filename. Never use
  # unverified paths from a downloaded manifest to select files to hash.
  (cd "$dest"; shasum -a 256 "$name") > "$dest/entry"
  cmp "$dest/entry" "$dir/SHA256SUMS" || fail "Invalid SHA256SUMS for $target."
  cat "$dest/entry" >> "$dest/SHA256SUMS"
done
rm "$dest/entry"
(cd "$dest"; shasum -a 256 -c SHA256SUMS)
