#!/usr/bin/env bash
# The supplied library must be the OHOS build of the observed native fixture.
set -euo pipefail

: "${OHOS_CLANG:?Set OHOS_CLANG to the matching SDK clang}"
: "${OHOS_SYSROOT:?Set OHOS_SYSROOT to the matching SDK sysroot}"
core=${1:?Absolute path to the OHOS libactron_smoke.so}
output=${2:?Fresh output directory}
[[ "$core" == /* && -s "$core" && "$(basename "$core")" == libactron_smoke.so ]]
[[ ! -e "$output" && ! -L "$output" && -d "$(dirname -- "$output")" ]]
here=$(cd -- "$(dirname -- "$0")" && pwd)
readelf=${READELF:-readelf}
"$readelf" -h "$core" | grep -Eq 'Machine:[[:space:]]+AArch64'
"$readelf" --wide --dyn-syms "$core" | awk '$4 == "FUNC" && $5 == "GLOBAL" && $7 != "UND" && $8 == "actron_native_smoke_observe" {found=1} END {exit !found}'
dynamic=$("$readelf" -d "$core")
grep -Fq '[libffrt.z.so]' <<< "$dynamic"
grep -Fq '[libhilog_ndk.z.so]' <<< "$dynamic"
if grep -Eq '\((RPATH|RUNPATH)\)' <<< "$dynamic"; then
    echo 'Unexpected native library search path in the OHOS core.' >&2
    exit 1
fi

stage=$(mktemp -d "$(dirname -- "$output")/.actron-observed.XXXXXX")
trap 'rm -rf -- "$stage"' EXIT
cp "$core" "$stage/libactron_smoke.so"
"$OHOS_CLANG" --target=aarch64-linux-ohos --sysroot="$OHOS_SYSROOT" \
    -std=c17 -Wall -Wextra -Werror -fPIC -shared -pthread -Wl,--no-undefined \
    -Wl,-soname,libactron_observed_napi.so "$here/bridge.c" -L"$stage" \
    -lactron_smoke -l:libace_napi.z.so -o "$stage/libactron_observed_napi.so"
"$readelf" -h "$stage/libactron_observed_napi.so" | grep -Eq 'Machine:[[:space:]]+AArch64'
"$readelf" -d "$stage/libactron_observed_napi.so" | grep -F '[libactron_smoke.so]'
"$readelf" -d "$stage/libactron_observed_napi.so" | grep -F '[libace_napi.z.so]'
# Never overwrite even if another process created the destination while linking.
mv --no-clobber --no-target-directory "$stage" "$output"
[[ ! -e "$stage" ]]
printf 'Built native observed fixture; HAP and device execution not verified.\n'
