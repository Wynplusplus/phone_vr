#!/bin/bash
# Downloads the unmodified app that the "full" build carries, and checks it
# against a pinned checksum.
set -euo pipefail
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
fetch com.swordfish.lemuroid d44cfa0cdc3e43fd91df97f625938366ccef9793b06a80b9e6fad97a6cd88e51 \
    "https://github.com/Swordfish90/Lemuroid/releases/download/1.17.0/lemuroid-app-free-dynamic-release.apk"
