#!/usr/bin/env bash
# Linux, GCC or Clang and a JDK with JNI headers.
set -euo pipefail
root=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/../.." && pwd)
if [[ -n ${JAVA_HOME:-} ]]; then
    jdk="$JAVA_HOME"
else
    javac_path=$(realpath "$(command -v javac)")
    jdk=$(dirname "$(dirname "$javac_path")")
fi
tmp=$(mktemp -d)
trap 'rm -f "$tmp/android/log.h" "$tmp/usb_transport_test"; rmdir "$tmp/android" "$tmp"' EXIT
mkdir "$tmp/android"
cat > "$tmp/android/log.h" <<'LOG_H'
#include <stdarg.h>
#include <stdio.h>
#define ANDROID_LOG_WARN 5
static inline int __android_log_print(int level, const char *tag, const char *format, ...) {
    (void)level;
    fprintf(stderr, "%s: ", tag);
    va_list args;
    va_start(args, format);
    const int rc = vfprintf(stderr, format, args);
    va_end(args);
    fputc('\n', stderr);
    return rc;
}
LOG_H
usb="$root/app/src/main/cpp/usb"
"${CC:-cc}" -std=c11 -Wall -Wextra -Werror -O1 -g -fsanitize=address,undefined \
    -I "$tmp" -I "$jdk/include" -I "$jdk/include/linux" -I "$usb" \
    "$root/app/src/test/cpp/usb_transport_test.c" "$usb/uac_core.c" "$usb/dsd_packer.c" \
    -pthread -lm -o "$tmp/usb_transport_test"
"$tmp/usb_transport_test"
