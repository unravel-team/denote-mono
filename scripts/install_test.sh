#!/bin/sh
# Offline release contract. Optional argument: freshly built native executable.
set -eu
repo=$PWD
work=$(mktemp -d "$PWD/.install-test.XXXXXXXX")
trap 'rm -rf "$work"' 0
trap 'exit 1' HUP INT TERM
export HOME="$work/home" TMPDIR="$work/tmp" RELEASE="$work/release" REPO_ROOT="$repo"
mkdir -p "$HOME" "$TMPDIR" "$RELEASE" "$work/bin" "$work/package"
export PATH="$work/bin:$PATH"
cat > "$work/bin/curl" <<'MOCK'
#!/bin/sh
set -eu
while [ "$#" -gt 1 ]; do
  case $1 in --output) dest=$2; shift 2 ;; *) shift ;; esac
done
base=https://github.com/unravel-team/denote-mono/releases
case $1 in
  https://raw.githubusercontent.com/unravel-team/denote-mono/main/install.sh) cp "$REPO_ROOT/install.sh" "$dest" ;;
  "$base/latest") printf '%s/tag/v1.2.9' "$base" ;;
  "$base/download/v1.2.9/"*) cp "$RELEASE/${1##*/}" "$dest" ;;
  *) exit 22 ;;
esac
MOCK
chmod +x "$work/bin/curl"
# Reject Intel macOS before a network lookup, including check-only updates.
printf '#!/bin/sh\ncase $1 in -s) echo Darwin ;; -m) echo x86_64 ;; esac\n' > "$work/bin/uname"
chmod +x "$work/bin/uname"
for args in '' '--update unused 1.2.9 --check'; do
  if sh install.sh $args > "$work/result" 2>&1; then exit 1; fi
  grep -Fq 'Intel macOS is unsupported' "$work/result"
done
rm "$work/bin/uname"
asset=denote_1.2.9_$(bash scripts/release-tools.sh platform).tar.gz
package() {
  printf '#!/bin/sh\necho "denote %s"\n' "$1" > "$work/package/denote"
  COPYFILE_DISABLE=1 tar -czf "$RELEASE/$asset" -C "$work/package" denote
  (cd "$RELEASE"; shasum -a 256 "$asset" > SHA256SUMS)
}
package 1.2.9
awk '/^## Installation$/{install=1} install && /^```sh$/{block=1;next} block && /^```$/{exit} block' README.md > "$work/paste"
target=$HOME/.local/bin/denote
paste_test() {
  "$@" "$work/paste" > "$work/result"
  grep -q 'denote skill setup' "$work/result"
  [ "$("$target" --version)" = 'denote 1.2.9' ]
  rm "$target"
}
paste_test sh
if command -v fish >/dev/null; then paste_test fish --no-config; else echo 'fish unavailable; skipped fish paste'; fi

# Use a renamed executable and a different PATH hit. Native mode exercises
# the actual CLI dispatch; default tests run the same embedded shell program.
real="$work/bin/actual denote"
link=$work/linked
ln -s "$real" "$link"
if [ "$#" = 1 ]; then
  cp "$1" "$real"
else
  printf '#!/bin/sh\necho "denote 1.2.100"\n' > "$real"
  chmod +x "$real"
fi
old=$("$link" --version)
printf '#!/bin/sh\necho decoy\n' > "$work/bin/denote"
chmod +x "$work/bin/denote"
native=$#
update() {
  if [ "$native" = 1 ]; then "$link" update "$@"; else sh install.sh --update "$real" "${old#denote }" "$@"; fi
}
refused() {
  if update "$@"; then echo 'Expected refusal' >&2; exit 1; fi
  [ "$("$link" --version)" = "$old" ]
  [ -z "$(find "$work/bin" -name '.denote-install.*')" ]
}
# No release files are available during check, and no writes are allowed.
mv "$RELEASE" "$work/hidden"
chmod 555 "$work/bin"
update --check > "$work/result"
grep -Fq "Installed: v${old#denote }; requested: v1.2.9" "$work/result"
[ "$("$link" --version)" = "$old" ]
chmod 755 "$work/bin"
mv "$work/hidden" "$RELEASE"
refused
rm "$RELEASE/SHA256SUMS"
refused v1.2.9
printf '%064d  another-asset\n' 0 > "$RELEASE/SHA256SUMS"
refused v1.2.9
package 1.2.9
cp "$RELEASE/SHA256SUMS" "$work/sum"
cat "$work/sum" >> "$RELEASE/SHA256SUMS"
refused v1.2.9
cp "$work/sum" "$RELEASE/SHA256SUMS"
printf 'corrupt' >> "$RELEASE/$asset"
refused v1.2.9
rm "$RELEASE/$asset"
refused v1.2.9
package 1.2.8
refused v1.2.9
package 1.2.9
update v1.2.9
[ -L "$link" ] && [ "$("$real" --version)" = 'denote 1.2.9' ] && [ "$(denote)" = decoy ] || exit 1
printf 'Offline release installation and update passed.\n'
