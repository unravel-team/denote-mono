#!/usr/bin/env bash
set -euo pipefail
command -v git-cliff >/dev/null || { echo 'release-notes requires git-cliff.' >&2; exit 2; }
version=$(bash scripts/version.sh build-version)
# First release under the owner-publish policy: exclude everything up to 0.7.120.
base=b1ede211d6324eb2f0d3812fd69eac020d31925e
git merge-base --is-ancestor "$base" HEAD
# Only use release tags in the interval (base, HEAD). Ignore unrelated tags.
tags=$(git tag --merged HEAD^ --sort=-version:refname)
while IFS= read -r tag; do
  [[ $tag =~ ^v[0-9]+\.[0-9]+\.[0-9]+$ ]] || continue
  if git merge-base --is-ancestor "$base" "$tag"; then base=$tag; break; fi
done <<< "$tags"
git-cliff --config cliff.toml --tag "v$version" "$base..HEAD"
