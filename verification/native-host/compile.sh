#!/usr/bin/env bash
set -euo pipefail

# Use a matching compiler and dependency set from the README. Never use a Linux
# KLIB for an OHOS target (their runtime ABI is different).
: "${KONANC:?Set KONANC to the absolute path of Kotlin/Native bin/konanc}"
: "${COROUTINES_KLIB:?Set COROUTINES_KLIB to the absolute path of the target coroutine KLIB}"
: "${ATOMICFU_KLIB:?Set ATOMICFU_KLIB to the absolute path of the target atomicfu KLIB}"
target=${1:-linux_x64}
case "$target" in
    linux_x64|linux_arm64|ohos_arm64) ;;
    *) printf 'Unsupported target: %s\n' "$target" >&2; exit 2 ;;
esac
repo=$(cd -- "$(dirname -- "$0")/../.." && pwd)
cd "$repo"
output="$repo/build/native-host/$target"
mkdir -p "$output"
common=actron-statechart/src/commonMain/kotlin
posix=actron-statechart/src/posixMain/kotlin
# The Linux leaf supplies stat.modifiedMillis() via POSIX st_mtim, also
# present in the pinned OHOS toolchain. This is intentionally not an OHOS
# production source set or a published platform coordinate.
linux=actron-statechart/src/linuxMain/kotlin
args=$(mktemp)
trap 'rm -f -- "$args"' EXIT
{
    printf '%s\n' '-Xfragments=common,posix,linux' '-Xfragment-refines=linux:posix,posix:common'
    for pair in "common:$common" "posix:$posix" "linux:$linux"; do
        find "${pair#*:}" -type f -name '*.kt' | LC_ALL=C sort | while IFS= read -r source; do
            printf '"-Xfragment-sources=%s:%s"\n"%s"\n' "${pair%%:*}" "$source" "$source"
        done
    done
} >"$args"

dependencies=(-library "$COROUTINES_KLIB" -library "$ATOMICFU_KLIB")
if [[ "$target" == ohos_arm64 ]]; then
    : "${COROUTINES_INTEROP_KLIB:?Set COROUTINES_INTEROP_KLIB to the matching OHOS cinterop KLIB}"
    : "${ATOMICFU_INTEROP_KLIB:?Set ATOMICFU_INTEROP_KLIB to the matching OHOS cinterop KLIB}"
    dependencies+=(-library "$COROUTINES_INTEROP_KLIB" -library "$ATOMICFU_INTEROP_KLIB" -Xpartial-linkage-loglevel=error)
fi
core="$output/actron-statechart.klib"
"$KONANC" -Xmulti-platform -target "$target" -produce library "${dependencies[@]}" -o "$core" "@$args"
"$KONANC" -target "$target" -produce dynamic "${dependencies[@]}" -library "$core" \
    -o "$output/libactron_smoke" verification/native-host/NativeHostSmoke.kt

if [[ "$target" == linux_x64 && $(uname -s) == Linux && $(uname -m) == x86_64 ]]; then
    "${CC:-cc}" -std=c17 -Wall -Wextra -Werror verification/native-host/host.c \
        -L"$output" '-Wl,-rpath,$ORIGIN' -lactron_smoke -o "$output/native-host"
    "$output/native-host"
fi
