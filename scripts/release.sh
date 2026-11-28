#!/usr/bin/env bash
# Run at the repository root. CI runs the style gates on a separate runner.
set -euo pipefail
fail() { echo "$*" >&2; exit 1; }
clean_source() {
  local changes
  changes=$(git status --porcelain --untracked-files=all) || exit 1
  [[ -z $changes ]] || fail 'Release requires a clean checkout of the source commit.'
}
clean_source
commit=$(git rev-parse HEAD)
version=$(bash scripts/version.sh build-version)
platform=$(bash scripts/release-tools.sh platform)
graal=$(bash scripts/release-tools.sh graal)
cli=$(bash scripts/release-tools.sh cli)
# Prefer the provisioned toolchain; also recognize the local macOS bundle.
for home in "${GRAALVM_HOME:-}" "${JAVA_HOME:-}" "$HOME"/.local/share/graalvm/graalvm-jdk-"$graal"+*/Contents/Home; do
  [[ -x $home/bin/native-image ]] || continue
  info=$("$home/bin/native-image" --version)
  if [[ $info == *"Oracle GraalVM $graal+"* ]]; then break; fi
  home=''
done
[[ -n $home && -x $home/bin/native-image && ${info:-} == *"Oracle GraalVM $graal+"* ]] || fail "Set GRAALVM_HOME to Oracle GraalVM $graal."
export JAVA_HOME="$home" PATH="$home/bin:$PATH"
[[ $(clojure --version) == "Clojure CLI version $cli" ]] || fail "Expected Clojure CLI $cli."
case ${1:-} in
  local) make check ;;
  workflow) make check-reflection ;;
  *) exit 2 ;;
esac
env -i HOME="$HOME" PATH="$PATH" JAVA_HOME="$JAVA_HOME" make test
make uberjar
make native-image NATIVE_IMAGE="$home/bin/native-image"

mkdir -p dist
work=$(mktemp -d "$PWD/dist/.release.XXXXXXXX")
trap 'rm -rf "$work"' EXIT
name=denote_${version}_${platform}.tar.gz
mkdir "$work/package" "$work/unpacked"
cp projects/denote-cli/target/denote LICENSE "$work/package/"
cp -R LICENSES "$work/package/"
cp -RL "$home/legal" "$work/package/LICENSES/graalvm"
COPYFILE_DISABLE=1 tar -czf "$work/$name" -C "$work/package" denote LICENSE LICENSES
tar -xzf "$work/$name" -C "$work/unpacked"
scripts/artifact-smoke.sh "$work/unpacked/denote" "$version"
make test-install NATIVE_TEST_BIN="$work/unpacked/denote"
clean_source
[[ $(git rev-parse HEAD) == "$commit" ]] || fail 'Source commit changed during build.'
(cd "$work"; shasum -a 256 "$name" > SHA256SUMS; shasum -a 256 -c SHA256SUMS)
mv "$work/$name" "$work/SHA256SUMS" dist/
echo "Verified dist/$name from $commit"
