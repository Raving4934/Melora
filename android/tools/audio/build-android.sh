#!/usr/bin/env bash
set -euo pipefail

if [[ $# != 7 && $# != 8 ]]; then
    printf 'Usage: %s <ndk-dir> <abi> <min-api> <cache-dir> <jni-source> <output-dir> <offline:true|false> [ffmpeg-source-dir]\n' "$0" >&2
    exit 2
fi

ndk_dir=$(realpath "$1")
abi=$2
min_api=$3
cache_dir=$(realpath -m "$4")
jni_source=$(realpath "$5")
output_dir=$(realpath -m "$6")/$abi
offline=$7
custom_source=${8:-}
version=9.1
source_sha256=1a4d394ae63d190a526cd052eb4415c156b5c5e2df37efab41a7de0b8fde2433

fail() {
    printf 'Melora audio: %s\n' "$*" >&2
    exit 1
}

case "$abi" in
    arm64-v8a) arch=aarch64; compiler_target=aarch64-linux-android; arch_flags=() ;;
    x86_64) arch=x86_64; compiler_target=x86_64-linux-android; arch_flags=(--disable-x86asm) ;;
    *) fail "Unsupported ABI: $abi" ;;
esac
[[ "$min_api" =~ ^[0-9]+$ && "$min_api" -ge 26 ]] || fail "Invalid minimum API: $min_api"
[[ "$offline" == true || "$offline" == false ]] || fail "Invalid offline flag: $offline"
[[ "$cache_dir" != *[[:space:]]* ]] || fail "FFmpeg cache path must have no spaces. Set melora.ffmpegCacheDir."
[[ -f "$jni_source" ]] || fail "JNI source not found: $jni_source"
toolchain="$ndk_dir/toolchains/llvm/prebuilt/linux-x86_64"
[[ -x "$toolchain/bin/${compiler_target}${min_api}-clang" ]] || fail "NDK Linux x86_64 toolchain not found: $ndk_dir"

mkdir -p "$cache_dir"
work_dir=$(mktemp -d "$cache_dir/work.XXXXXXXX")
trap 'rm -rf -- "$work_dir"' EXIT
ln -s "$toolchain" "$work_dir/ndk"
tools_dir="$work_dir/ndk/bin"
clang="$tools_dir/${compiler_target}${min_api}-clang"
link_flags=(-Wl,--no-undefined,--gc-sections,--pack-dyn-relocs=android,-Bsymbolic-functions,-z,max-page-size=16384)

verify_archive() {
    printf '%s  %s\n' "$source_sha256" "$1" | sha256sum --check --status
}

prepare_official_source() {
    local archive="$cache_dir/downloads/ffmpeg-$version.tar.xz"
    mkdir -p "$cache_dir/downloads" "$cache_dir/sources"
    exec {source_lock}>"$cache_dir/downloads/ffmpeg-$version.lock"
    flock "$source_lock"
    if [[ ! -f "$archive" ]]; then
        [[ "$offline" == false ]] || fail "Offline build requires $archive"
        curl --fail --silent --show-error --location --retry 3 --proto '=https' --proto-redir '=https' \
            "https://ffmpeg.org/releases/ffmpeg-$version.tar.xz" --output "$work_dir/source.tar.xz"
        verify_archive "$work_dir/source.tar.xz" || fail "Downloaded FFmpeg archive SHA-256 mismatch"
        mv "$work_dir/source.tar.xz" "$archive"
    fi
    verify_archive "$archive" || fail "FFmpeg archive SHA-256 mismatch: $archive"
    if [[ ! -f "$source_dir/configure" ]]; then
        mkdir "$work_dir/source"
        tar -xJf "$archive" --strip-components=1 -C "$work_dir/source"
        mv -T "$work_dir/source" "$source_dir"
    fi
    exec {source_lock}>&-
}

build_ffmpeg() (
    mkdir "$work_dir/build" "$work_dir/compiled"
    cd "$work_dir/build"
    ln -s "$source_dir" src
    "$source_dir/configure" \
        --target-os=android --arch="$arch" --enable-cross-compile "${arch_flags[@]}" \
        --cc="$clang" --ar="$tools_dir/llvm-ar" --ranlib="$tools_dir/llvm-ranlib" \
        --nm="$tools_dir/llvm-nm" --strip="$tools_dir/llvm-strip" \
        --disable-autodetect --disable-everything --disable-network \
        --disable-doc --disable-programs --disable-debug \
        --disable-avdevice --disable-avfilter --disable-swscale \
        --disable-gpl --disable-nonfree --disable-version3 \
        --enable-static --disable-shared --enable-small --enable-pic \
        --enable-demuxer=ape,mov,asf,dsf,iff,mp3,ogg --enable-parser=mpegaudio,opus \
        --enable-decoder=ape,alac,wmav1,wmav2,wmapro,wmalossless,wmavoice,dsd_lsbf,dsd_msbf,dsd_lsbf_planar,dsd_msbf_planar,dst,flac,mp3float,aac,opus \
        --enable-swresample --extra-cflags='-ffunction-sections -fdata-sections'
    make -j "${MELORA_CODEC_JOBS:-4}"
    cat > exports.map <<'MAP'
LIBMELORA_AV_1 {
    global:
        av*;
        swr_*;
        swresample_*;
    local:
        *;
};
MAP
    "$clang" -shared "${link_flags[@]}" -Wl,-soname,libmelora_av.so,--version-script,exports.map \
        -Wl,--whole-archive libavformat/libavformat.a libavcodec/libavcodec.a \
        libswresample/libswresample.a libavutil/libavutil.a -Wl,--no-whole-archive \
        -lm -ldl -o "$work_dir/compiled/libmelora_av.so"
    "$tools_dir/llvm-strip" --strip-unneeded "$work_dir/compiled/libmelora_av.so"
    install -Dm644 libavutil/avconfig.h "$work_dir/compiled/libavutil/avconfig.h"
)

if [[ -n "$custom_source" ]]; then
    # 重编自备源码时，使用独立临时目录并保留官方源包与库的缓存。
    [[ -f "$custom_source/configure" ]] || fail "FFmpeg source not found: $custom_source"
    source_dir="$work_dir/source"
    mkdir "$source_dir"
    cp -a "$custom_source"/. "$source_dir"
    build_ffmpeg
    library_dir="$work_dir/compiled"
else
    source_dir="$cache_dir/sources/ffmpeg-$version-$source_sha256"
    prepare_official_source
    revision=$(sed -n 's/^Pkg\.Revision[[:space:]]*=[[:space:]]*//p' "$ndk_dir/source.properties")
    [[ "$revision" =~ ^[0-9.]+$ ]] || fail "Invalid NDK revision: $revision"
    script_sha256=$(sha256sum "${BASH_SOURCE[0]}" | cut -d ' ' -f 1)
    key="ffmpeg-$version-$source_sha256-$abi-api$min_api-ndk$revision-$script_sha256"
    mkdir -p "$cache_dir/libraries"
    library_dir="$cache_dir/libraries/$key"
    exec {library_lock}>"$library_dir.lock"
    flock "$library_lock"
    if [[ ! -s "$library_dir/libmelora_av.so" || ! -s "$library_dir/libavutil/avconfig.h" ]]; then
        build_ffmpeg
        rm -rf -- "$library_dir"
        mv -T "$work_dir/compiled" "$library_dir"
    fi
    exec {library_lock}>&-
fi

"$clang" -shared -Os -fPIC -fvisibility=hidden -ffunction-sections -fdata-sections \
    "${link_flags[@]}" -Wl,-soname,libmelora_audio.so \
    -I"$library_dir" -I"$source_dir" "$jni_source" \
    -L"$library_dir" -lmelora_av -lm -llog -o "$work_dir/libmelora_audio.so"
"$tools_dir/llvm-strip" --strip-unneeded "$work_dir/libmelora_audio.so"
install -Dm644 "$library_dir/libmelora_av.so" "$output_dir/libmelora_av.so"
install -Dm644 "$work_dir/libmelora_audio.so" "$output_dir/libmelora_audio.so"
