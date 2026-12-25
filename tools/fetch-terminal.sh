#!/bin/bash
# Downloads what the Terminal page runs: Termux's official base system, and proot,
# which lets it live in ShineView's own folder. Everything is checked against
# pinned checksums. Usage: tools/fetch-terminal.sh [arm64-v8a|x86_64]...
# Termux only keeps the newest packages: if one is gone, update version and checksum.
set -euo pipefail
cd "$(dirname "$0")/.."
[ $# -gt 0 ] || set -- arm64-v8a
release=bootstrap-2026.12.20-r1%2Bapt.android-7
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
fetch() { # file checksum url
    curl -fsSL --retry 3 --retry-all-errors -o "$1" "$3"
    echo "$2  $1" | sha256sum -c --quiet
}
unpack() { # package.deb folder
    mkdir -p "$2"
    (cd "$2" && ar x "$1" data.tar.xz && tar xf data.tar.xz --strip-components=6 && rm data.tar.xz)
}
for abi in "$@"; do
    case $abi in
        arm64-v8a) arch=aarch64
            boot=72825dd591bf09d412bc0f0f1f911c2971a121d9aa8c67e4651d4a595f651309
            proot=da329490a50b9708d3be17357013cb3cd1c20b84c1849b51d437cb19ea2b1439
            talloc=9e1a28ccd53d96cf3f45ee51275f006f642cada4ee551dc38a1a96d4978d753d
            shmem=0da3a24d558b93c92bcf8d611e0826a99ff96e396b148e6cdf33b47c47c57ff6 ;;
        x86_64) arch=x86_64 # for the emulator
            boot=be1914ff2f2f9fafb87da83c1ab5bfa3e098c4c44f3336e843b0c7759d4ba993
            proot=34ffe5451db21351365202c4932b0713d668628c34aad4a04046fe2dacc9e388
            talloc=55769ac31bb6ff4ac4ef3df9e12d4d78a48ac788047d3b45581bdcf577c93fff
            shmem=ffa9e4c87467b158b148d0ff92dda796aa038276c2075af3269cdcdb06f25797 ;;
        *) echo "Unknown ABI $abi"; exit 1 ;;
    esac
    t=$tmp/$abi out=app/src/main/jniLibs/$abi pool=https://packages.termux.dev/apt/termux-main/pool/main
    mkdir -p "$t" "$out"
    fetch "$t/boot" $boot "https://github.com/termux/termux-packages/releases/download/$release/bootstrap-$arch.zip" &
    download=$!
    fetch "$t/proot.deb" $proot "$pool/p/proot/proot_5.1.107.105_$arch.deb"
    fetch "$t/talloc.deb" $talloc "$pool/libt/libtalloc/libtalloc_2.6.0_$arch.deb"
    fetch "$t/shmem.deb" $shmem "$pool/liba/libandroid-shmem/libandroid-shmem_0.7_$arch.deb"
    wait $download
    for p in proot talloc shmem; do unpack "$t/$p.deb" "$t/$p"; done
    # Android only installs, and only lets apps run, files named lib*.so.
    cp "$t/proot/bin/proot" "$t/libproot.so"
    cp "$t/proot/libexec/proot/loader" "$t/libproot-loader.so"
    cp -L "$t/talloc/lib/libtalloc.so.2" "$t/libtalloc.so"
    cp "$t/shmem/lib/libandroid-shmem.so" "$t/libandroid-shmem.so"
    sed -i 's/libtalloc\.so\.2/libtalloc.so\x00\x00/g' "$t/libproot.so" "$t/libtalloc.so"
    mv "$t/boot" "$t/libtermux-bootstrap.so"
    install -m 755 "$t"/lib*.so "$out/"
    echo "$abi: OK"
done
