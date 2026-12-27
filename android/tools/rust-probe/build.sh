#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
sdk="${ANDROID_HOME:-$(sed -n 's/^sdk.dir=//p' ../../local.properties)}"
tools="$sdk/ndk/30.0.16248370/toolchains/llvm/prebuilt/linux-x86_64/bin"
out=build/native/arm64-v8a
mkdir -p "$out"
cargo build --offline --release --locked --target aarch64-linux-android
"$tools/aarch64-linux-android26-clang" -Wall -Werror -fPIC -O3 -shared -fvisibility=hidden \
    -Wl,--exclude-libs,ALL,--gc-sections,--no-undefined,-z,max-page-size=16384 \
    bridge.c target/aarch64-linux-android/release/libmelora_probe.a -ldl -llog -lm -o "$out/libprobe.so"
"$tools/llvm-strip" --strip-unneeded "$out/libprobe.so"
cd ../..
./gradlew --offline --console=plain -I tools/rust-probe/probe.gradle :app:assembleRelease "$@"
