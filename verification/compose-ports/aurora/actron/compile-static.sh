#!/usr/bin/env bash
set -euo pipefail

# Use a matching compiler and dependency set from the README. Never use a Linux
# KLIB for an OHOS target (their runtime ABI is different).
: "${KONANC:?Set KONANC to the absolute path of Kotlin/Native bin/konanc}"
: "${COROUTINES_KLIB:?Set COROUTINES_KLIB to the absolute path of the target coroutine KLIB}"
: "${ATOMICFU_KLIB:?Set ATOMICFU_KLIB to the absolute path of the target atomicfu KLIB}"
checkout="${1:?Absolute Actron checkout}"
target="${2:?linux_x64 or linux_arm64}"
case "$target" in
    linux_x64|linux_arm64) ;;
    *) printf 'Unsupported target: %s\n' "$target" >&2; exit 2 ;;
esac
cd "$checkout"
output="$checkout/build/native-host/$target"
mkdir -p "$output"
common=actron-statechart/src/commonMain/kotlin
posix=actron-statechart/src/posixMain/kotlin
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
core="$output/actron-statechart.klib"
"$KONANC" -Xmulti-platform -target "$target" -produce library "${dependencies[@]}" -o "$core" "@$args"
"$KONANC" -target "$target" -produce static "${dependencies[@]}" -library "$core" \
    -o "$output/libactron_smoke" verification/native-host/NativeHostSmoke.kt
