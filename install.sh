#!/bin/sh
set -eu

fail() { printf 'denote: %s\n' "$*" >&2; exit 1; }
get() {
  curl --disable --fail --silent --show-error --location --proto '=https' --proto-redir '=https' --connect-timeout 10 --max-time 600 "$@"
}
valid_tag() {
  case $1 in *[!v0-9.]*) return 1 ;; esac
  printf '%s\n' "$1" | grep -Eq '^v(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$'
}

case $(uname -s) in Darwin) os=darwin ;; Linux) os=linux ;; *) fail 'Unsupported operating system.' ;; esac
case $(uname -m) in arm64|aarch64) arch=arm64 ;; x86_64|amd64) arch=amd64 ;; *) fail 'Unsupported CPU.' ;; esac
[ "$os-$arch" != darwin-amd64 ] || fail 'Intel macOS is unsupported. Use Apple Silicon or Linux.'

current=
check=no
if [ "${1:-}" = --update ]; then
  # Supplied by the native CLI: canonical process path and embedded version.
  target=$2; current=$3; shift 3
  valid_tag "v$current" || fail 'Invalid installed version.'
  [ -f "$target" ] && [ ! -L "$target" ] || fail 'Expected a regular installed file.'
  installed=$("$target" --version) && [ "$installed" = "denote $current" ] || fail 'Install target does not report the running denote version.'
  if [ "${1:-}" = --check ]; then check=yes; shift; [ "$#" = 0 ] || fail 'Unexpected argument after --check.'; fi
else
  target=$HOME/.local/bin/denote
fi
[ "$#" -le 1 ] || fail 'Expected at most one release tag: vMAJOR.MINOR.PATCH.'
releases=https://github.com/unravel-team/denote-mono/releases
if [ "$#" = 1 ]; then
  tag=$1
else
  url=$(get --head --output /dev/null --write-out '%{url_effective}' "$releases/latest") || fail 'Cannot resolve latest release.'
  case $url in "$releases/tag/"*) tag=${url#"$releases/tag/"} ;; *) fail 'Unexpected latest release URL.' ;; esac
fi
valid_tag "$tag" || fail 'Expected a release tag such as v1.2.3.'
version=${tag#v}
if [ -n "$current" ]; then
  printf 'Installed: v%s; requested: %s\n' "$current" "$tag"
  [ "$check" = no ] || exit 0
  [ "$version" != "$current" ] || exit 0
  if [ "$#" = 0 ]; then
    awk -v a="$version" -v b="$current" 'BEGIN {
      split(a,x,"[.]"); split(b,y,"[.]"); for(i=1;i<=3;i++) {
        if(length(x[i])!=length(y[i])) exit !(length(x[i])>length(y[i]));
        if(x[i]"."!=y[i]".") exit !(x[i]"." > y[i]".");
      }
    }' || fail 'Refusing an implicit downgrade. Specify the older tag explicitly.'
  fi
fi
asset=denote_${version}_${os}_${arch}.tar.gz
[ ! -d "$target" ] || fail 'Install target is a directory.'
dir=$(dirname "$target")
mkdir -p "$dir"
work=$(mktemp -d "$dir/.denote-install.XXXXXXXX")
trap 'rm -rf "$work"' 0
trap 'exit 1' HUP INT TERM
for name in SHA256SUMS "$asset"; do
  get --output "$work/$name" "$releases/download/$tag/$name" || fail "Cannot download $name for $tag."
done
expected=$(awk -v asset="$asset" '$2==asset {n++; hash=$1; if(NF!=2 || length(hash)!=64 || hash~/[^0-9a-f]/) bad=1} END {if(n!=1 || bad) exit 1; print hash}' "$work/SHA256SUMS") || fail "Expected exactly one SHA256SUMS entry for $asset."
if command -v sha256sum >/dev/null 2>&1; then
  actual=$(sha256sum < "$work/$asset")
else
  actual=$(shasum -a 256 < "$work/$asset") || fail 'Cannot compute SHA-256.'
fi
[ "${actual%% *}" = "$expected" ] || fail "Checksum mismatch for $asset."
tar -xzOf "$work/$asset" denote > "$work/denote"
chmod 755 "$work/denote"
reported=$("$work/denote" --version) && [ "$reported" = "denote $version" ] || fail 'Downloaded executable failed its version check.'
mv -f "$work/denote" "$target"
printf 'Installed %s at %s\nNext: denote skill setup\n' "$tag" "$target"
