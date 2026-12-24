#!/usr/bin/env bash
set -euo pipefail

if [[ $# != 4 ]]; then
    echo "usage: $0 PI_SDK_ROOT QUICKJS_ROOT VERIFIED_UI_ARTIFACT NEW_SCRATCH_DIRECTORY" >&2
    exit 2
fi
here=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
sdk=$(realpath -- "$1")
quickjs=$(realpath -- "$2")
artifact=$(realpath -- "$3")
work=$(realpath -m -- "$4")
[[ -f "$sdk/toolchain/share/toolchain-aarch64-kos.cmake" ]]
[[ -f "$quickjs/kos-obj/libquickjs.a" ]]
[[ -f "$sdk/examples/framebuffer_qr_writer/qr_writer/src/nuklear_skia.h" ]]
mkdir -- "$work"
# The vendor example is a local packaging control, not a production security policy.
# Do not flash or boot its permissive development image.
cp -a -- "$sdk/examples/framebuffer_qr_writer" "$work/ui"
native="$work/ui/qr_writer/src"
cp -- "$here/pi-ui.cpp" "$native/main.cpp"
cp -- "$here/ui-bridge.c" "$here/ui-bridge.h" "$native/"
python3 "$here/embed-ui.py" "$artifact" "$native/actron-ui-js.h"
cat >>"$work/ui/qr_writer/CMakeLists.txt" <<'CMAKE'

target_sources(QrWriter PRIVATE src/ui-bridge.c)
target_include_directories(QrWriter SYSTEM PRIVATE "${QUICKJS_ROOT}")
target_link_libraries(QrWriter PRIVATE "${QUICKJS_ROOT}/kos-obj/libquickjs.a" m pthread)
CMAKE
export KOSCEDIR="$sdk" KOSCEVER=2.0.0.179
export PATH="$sdk/toolchain/bin:$PATH"
"$sdk/toolchain/bin/cmake" -S "$work/ui" -B "$work/ui/build" \
    -D CMAKE_TOOLCHAIN_FILE="$sdk/toolchain/share/toolchain-aarch64-kos.cmake" \
    -D QUICKJS_ROOT="$quickjs"
"$sdk/toolchain/bin/cmake" --build "$work/ui/build" --target QrWriter.kpa -j4
sha256sum "$work/ui/build/kpa/QrWriter.kpa"
