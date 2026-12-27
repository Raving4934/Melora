#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
out=$1
work=$2
mkdir -p "$work" "$out"
case "$3" in
    host)
        target=x86_64-unknown-linux-gnu
        cc=(cc "-I$JAVA_HOME/include" "-I$JAVA_HOME/include/linux")
        strip=strip
        ;;
    arm64-v8a|x86_64)
        if [[ $3 == arm64-v8a ]]; then target=aarch64-linux-android; else target=x86_64-linux-android; fi
        tools=$4/toolchains/llvm/prebuilt/linux-x86_64/bin
        cc=("$tools/$target$5-clang")
        strip="$tools/llvm-strip"
        ;;
    *) echo "Unsupported ABI $3" >&2; exit 1 ;;
esac
rustc --edition=2021 --crate-type=staticlib --target "$target" -C opt-level=3 -C panic=abort \
    -C codegen-units=1 src/lib.rs -o "$work/libdsp.a"
"${cc[@]}" -std=c11 -Wall -Werror -fPIC -fvisibility=hidden -O3 -shared \
    -Wl,--exclude-libs,ALL,--gc-sections,--no-undefined,-z,max-page-size=16384,-soname,libmelora_dsp.so \
    dsp.c "$work/libdsp.a" -lm -ldl -o "$out/libmelora_dsp.so"
"$strip" --strip-unneeded "$out/libmelora_dsp.so"
