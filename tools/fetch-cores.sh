#!/bin/bash
# Gets the emulator cores into app/src/main/jniLibs (not in git).
# Seven come ready-made from the Lemuroid project. The usual Super Nintendo and
# Mega Drive cores forbid commercial use, which the GPL does not allow; two free
# ones are built from source instead. Needs git, python3, make and the NDK.
set -eu
cd "$(dirname "$0")/.."
dir=$PWD/app/src/main/jniLibs
sdk=${ANDROID_HOME:-$HOME/Android/Sdk}
ndk=${ANDROID_NDK_HOME:-$sdk/ndk/29.0.14206865}
llvm=$ndk/toolchains/llvm/prebuilt/linux-x86_64
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
mkdir -p "$dir/arm64-v8a" "$dir/x86_64"

get() { # SHA-256, ABI, core
    out=$dir/$2/lib$3_libretro_android.so
    echo "$1  $out" | sha256sum -c --status 2>/dev/null && return
    curl -fsSL --retry 3 -o "$tmp/$2-$3" \
        "https://raw.githubusercontent.com/Swordfish90/LemuroidCores/1.17.0/lemuroid_core_$3/src/main/jniLibs/$2/lib$3_libretro_android.so"
    echo "$1  $tmp/$2-$3" | sha256sum -c --quiet
    mv "$tmp/$2-$3" "$out"
}
get a47b7abf60d5cf964e320b7db164379eef0201f05319a248f3f7591308aa2778 arm64-v8a fceumm
get 546c3f3a5517518b74258290983164638561c47fc779588f702a5cc215a5ec59 arm64-v8a gambatte
get 6487d7828b48d1f63d2233e45f5aa909f91543114355bf326364f430a37a32e9 arm64-v8a mednafen_pce_fast
get fbb03681b7d7ea4fa04bac0f60a005d9fcdc732ece3df1b715fabc19d1f9b2ab arm64-v8a mgba
get c7e44a9f6bfc67411a76d0253e12b546cd36746cc5adf2fffe68146544fe8d7a arm64-v8a mupen64plus_next_gles3
get 1c32c21dcc488889db7556bd0bd11c72219228f8d35d36bc30c640472af21fd3 arm64-v8a pcsx_rearmed
get 3154ccca93fa67d6bcabe1fe47cc5e69299501a5617ba005769757cd15450c2b arm64-v8a stella
get c10d9d4bc1c70c1eb62357429c0fc3df005a58099ef1ff6a5e1984c60e5980b1 x86_64 fceumm
get 2e6a13b4e1ac03309d46990786cd4465a1e80038eb441d38a12de8678943f2a8 x86_64 gambatte
get c62cb61ce36c8d0200d35d8877bfd9cd6bee16635f5d3c1748f56579001acd8f x86_64 mednafen_pce_fast
get 3ed96eb2299ac97e9400c2ddbd111c4877d2c5f4f1e2b9a22fba1845f1f16007 x86_64 mgba
get 59aaa8e0df8dd665dbf2b9a53c3a0ea3626b2b7c33b4bf2711d91b046fe99f6e x86_64 mupen64plus_next_gles3
get 0d3e89477595ed1952f1acbbea256a81aaeb12feeafb5ec8c0798be78b3db52f x86_64 pcsx_rearmed
get 70305e490a8173afc6b796eb3c69bf4d47c463beb83fffacc9b51f15b4e00890 x86_64 stella

source_of() { # name, commit
    git init -q "$tmp/$1"
    git -C "$tmp/$1" fetch -q --depth 1 "https://github.com/libretro/$1" "$2"
    git -C "$tmp/$1" checkout -q FETCH_HEAD
}
keep() { "$llvm/bin/llvm-strip" --strip-unneeded -o "$dir/$2/lib$3_libretro_android.so" "$1"; }

if [ ! -e "$dir/arm64-v8a/libmednafen_supafaust_libretro_android.so" ] || [ ! -e "$dir/x86_64/libmednafen_supafaust_libretro_android.so" ]; then
    source_of supafaust 642d1d1b6684aa7e306a02a89885f3f5456a5157
    src=$tmp/supafaust
    "$ndk/ndk-build" -j"$(nproc)" -C "$src" NDK_PROJECT_PATH="$src" APP_BUILD_SCRIPT="$src/jni/Android.mk" \
        NDK_APPLICATION_MK="$src/jni/Application.mk" APP_ABI="arm64-v8a x86_64" >/dev/null
    for abi in arm64-v8a x86_64; do keep "$src/libs/$abi/libretro.so" $abi mednafen_supafaust; done
fi

if [ ! -e "$dir/arm64-v8a/libblastem_libretro_android.so" ] || [ ! -e "$dir/x86_64/libblastem_libretro_android.so" ]; then
    source_of blastem efdf9c9018ad8cba7700cd19b9b706da12aa9f0a
    # Without this, x86_64 lacks two functions. ARM is not affected.
    sed -i 's/^#if defined(X86_32) || defined(X86_64)$/#if (defined(X86_32) || defined(X86_64)) \&\& !defined(NEW_CORE)/' "$tmp/blastem/sh2_util.c"
    for abi in arm64-v8a x86_64; do # linking takes some minutes
        cp -r "$tmp/blastem" "$tmp/$abi"
        make -C "$tmp/$abi" -f Makefile.libretro platform=android-${abi%-v8a} ANDROID_NDK_LLVM="$llvm" ANDROID_API=29 -j"$(nproc)" >/dev/null 2>&1
        keep "$tmp/$abi/blastem_libretro_android.so" $abi blastem
    done
fi
ls -l "$dir"/*
