#!/usr/bin/env bash
# Print the pins for this runner. Used before provisioning and during the build.
set -eu
case $(uname -s) in Darwin) os=darwin ;; Linux) os=linux ;; *) exit 2 ;; esac
case $(uname -m) in arm64|aarch64) arch=arm64 ;; x86_64) arch=amd64 ;; *) exit 2 ;; esac
graal=21.0.11
if [[ $os-$arch == darwin-amd64 ]]; then echo 'Intel macOS is unsupported.' >&2; exit 2; fi
case ${1:-} in
  graal) echo "$graal" ;;
  cli) echo 1.12.6.1673 ;;
  platform) echo "${os}_${arch}" ;;
  *) exit 2 ;;
esac
