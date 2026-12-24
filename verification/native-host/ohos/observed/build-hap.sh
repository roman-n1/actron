#!/usr/bin/env bash
# Build the isolated OpenHarmony debug HAP; no signing or installation.
set -euo pipefail

: "${OHOS_BASE_SDK_HOME:?Set the root containing 26.0.0/native, ets, js, toolchains and previewer}"
: "${HVIGOR_NODE_MODULES:?Set the directory containing @ohos/hvigor and @ohos/hvigor-ohos-plugin}"
libs=${1:?Absolute directory with real libactron_smoke.so and libactron_observed_napi.so}
cxx=${2:?Absolute path to the matching core compiler aarch64-linux-ohos/libc++_shared.so}
output=${3:?Fresh absolute project directory}
[[ "$libs" == /* && "$cxx" == /* && "$output" == /* && -s "$cxx" ]]
[[ ! -e "$output" && ! -L "$output" && -d "$(dirname -- "$output")" ]]
[[ "$HVIGOR_NODE_MODULES" == /* && "$OHOS_BASE_SDK_HOME" == /* ]]
here=$(cd -- "$(dirname -- "$0")" && pwd)
node=${NODE:-node}
readelf=${READELF:-readelf}
for part in native ets js toolchains previewer; do
    test -f "$OHOS_BASE_SDK_HOME/26.0.0/$part/oh-uni-package.json"
done
cli="$HVIGOR_NODE_MODULES/@ohos/hvigor/bin/hvigor.js"
test -f "$cli"
for so in "$libs/libactron_smoke.so" "$libs/libactron_observed_napi.so" "$cxx"; do
    "$readelf" -h "$so" | grep -Eq 'Machine:[[:space:]]+AArch64'
    "$readelf" -h "$so" | grep -Eq 'Type:[[:space:]]+DYN'
    if "$readelf" -d "$so" | grep -Eq '\((RPATH|RUNPATH)\)'; then
        echo "Unexpected native search path: $so" >&2
        exit 1
    fi
done
"$readelf" -d "$libs/libactron_smoke.so" | grep -F '[libffrt.z.so]'
"$readelf" -d "$libs/libactron_smoke.so" | grep -F '[libhilog_ndk.z.so]'
"$readelf" -d "$libs/libactron_observed_napi.so" | grep -F '[libactron_smoke.so]'
"$readelf" -d "$libs/libactron_observed_napi.so" | grep -F '[libace_napi.z.so]'
"$readelf" -d "$cxx" | grep -F '[libc++_shared.so]'
mkdir "$output"
cp -R "$here/hap-template/." "$output/"
mkdir -p "$output/entry/libs/arm64-v8a" "$output/entry/src/main/ets/pages" \
    "$output/entry/src/main/cpp/types/libactron_observed_napi" "$output/entry/oh_modules"
cp "$libs/libactron_smoke.so" "$libs/libactron_observed_napi.so" "$output/entry/libs/arm64-v8a/"
cp "$cxx" "$output/entry/libs/arm64-v8a/libc++_shared.so"
cp "$here/ObservedSmokePage.ets" "$output/entry/src/main/ets/pages/"
types="$output/entry/src/main/cpp/types/libactron_observed_napi"
cp "$here/index.d.ts" "$types/"
printf '{"name":"libactron_observed_napi.so","version":"0.0.0","types":"./index.d.ts"}\n' > "$types/oh-package.json5"
ln -s ../src/main/cpp/types/libactron_observed_napi "$output/entry/oh_modules/libactron_observed_napi.so"
ln -s "$HVIGOR_NODE_MODULES" "$output/node_modules"
mkdir "$output/.build-home"
(
    cd "$output"
    export HOME="$output/.build-home" NODE_PATH="$HVIGOR_NODE_MODULES"
    "$node" "$cli" --mode module -p product=default -p module=entry@default -p buildMode=debug \
        assembleHap --no-daemon --no-parallel --stacktrace | tee build.log
)
python3 "$here/verify-hap.py" "$output/entry/build/default/outputs/default/entry-default-unsigned.hap" \
    "$output/entry/libs/arm64-v8a"
