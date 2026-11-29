#!/usr/bin/env bash
# Hosted runners only. Keep syntax and paste checks enabled on every platform.
set -euo pipefail
cd "${RUNNER_TEMP:?}"
version=4.9.3
base=https://github.com/fish-shell/fish-shell/releases/download/$version
case $(uname -s)-$(uname -m) in
  Darwin-arm64) asset=fish-$version.app.zip; hash=3619fa92d540ed0dff4816594429290550d21b92226e0523457e5f0242c5e9a8 ;;
  Linux-aarch64) asset=fish-$version-linux-aarch64.tar.xz; hash=57349f0111728c64b703a84e611aa97ff4d1fa8466385d64e67bd5bc3ffa49fc ;;
  Linux-x86_64) asset=fish-$version-linux-x86_64.tar.xz; hash=8f643d10ad1abb0ef7072764c01ceb5cf61b2d373fda400cf60f0bad69b7e095 ;;
  *) exit 2 ;;
esac
curl --fail --silent --show-error --location "$base/$asset" -o "$asset"
printf '%s  %s\n' "$hash" "$asset" | shasum -a 256 -c -
if [[ $asset == *.zip ]]; then
  unzip -q "$asset"
  bin=$PWD/fish-$version.app/Contents/Resources/base/usr/local/bin
else
  sudo apt-get update -q
  sudo apt-get install -y --no-install-recommends zsh=5.9-6ubuntu2
  mkdir fish-bin
  tar -xJf "$asset" -C fish-bin fish
  bin=$PWD/fish-bin
fi
[[ $("$bin/fish" --version) == "fish, version $version" ]]
[[ $(zsh --version) == 'zsh 5.9 '* ]]
echo "$bin" >> "$GITHUB_PATH"
