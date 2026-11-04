#!/usr/bin/env bash
# Shared by Make and build.clj; packaging requires complete project history.
set -Eeu -o pipefail

root=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd -P)
version=$(<"$root/VERSION")
if [[ ! $version =~ ^(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$ ]]; then
  echo 'VERSION must contain major.minor without leading zeros.' >&2
  exit 2
fi

case ${1:-} in
  version|build-version) [[ $# == 1 ]] || exit 2 ;;
  *) echo 'usage: version.sh {version|build-version}' >&2; exit 2 ;;
esac

# Refuse enclosing repositories, unborn HEAD, shallow and incomplete history.
if top=$(git -C "$root" rev-parse --show-toplevel 2>/dev/null) &&
  [[ $(cd "$top" && pwd -P) == "$root" ]] &&
  shallow=$(git -C "$root" rev-parse --is-shallow-repository 2>/dev/null) &&
  [[ $shallow == false ]] &&
  count=$(git -C "$root" rev-list --count HEAD 2>/dev/null) &&
  [[ $count =~ ^[1-9][0-9]*$ ]]; then
  printf '%s.%s\n' "$version" "$count"
elif [[ $1 == build-version ]]; then
  echo 'Build requires full Git history at the project root and a HEAD commit.' >&2
  exit 2
else
  printf '%s.0-unknown\n' "$version"
fi
