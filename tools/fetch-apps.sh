#!/bin/bash
# Downloads the unmodified apps that the "full" build carries, and checks them
# against pinned checksums. Usage: tools/fetch-apps.sh [arm64-v8a|x86_64]
set -euo pipefail
abi=${1:-arm64-v8a}
case $abi in
    arm64-v8a) termux=72fdb596045116bf5ba1b5bdf5b26fddb9acc0bd074ad9f2da9eb0ae85e83a4e ;;
    x86_64) termux=3550e61f4d9eb49b712fd1bd9519dc37085a4d8eb597c57a340f0a64859b7144 ;; # for the emulator
    *) echo "Unknown ABI $abi"; exit 1 ;;
esac
dir=$(cd "$(dirname "$0")/.." && pwd)/app/src/full/assets/apps
mkdir -p "$dir"
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
fetch() { # package checksum url
    if ! echo "$2  $dir/$1.apk" | sha256sum -c --status 2>/dev/null; then
        # Remove a wrong version first, so that a failed download cannot be built.
        rm -f "$dir/$1.apk"
        curl -fsSL --retry 3 --retry-all-errors -o "$tmp/app" "$3"
        echo "$2  $tmp/app" | sha256sum -c --quiet
        mv "$tmp/app" "$dir/$1.apk"
    fi
    echo "$1: OK"
}
fetch com.termux "$termux" \
    "https://github.com/termux/termux-app/releases/download/v0.118.3/termux-app_v0.118.3%2Bgithub-debug_$abi.apk"
fetch com.swordfish.lemuroid d44cfa0cdc3e43fd91df97f625938366ccef9793b06a80b9e6fad97a6cd88e51 \
    "https://github.com/Swordfish90/Lemuroid/releases/download/1.17.0/lemuroid-app-free-dynamic-release.apk"
