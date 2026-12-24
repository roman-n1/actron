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
# Retain the vendor KPA rules, but give our app its own identity and remove
# QR-only dependencies. Exclude the sample's boot-image target entirely.
python3 - "$work/ui" <<'PYEDIT'
from pathlib import Path
import sys

project = Path(sys.argv[1])
root = project / "CMakeLists.txt"
source = root.read_text()
for old in ("find_package (ZXing REQUIRED)", "add_subdirectory (einit)"):
    assert source.count(old) == 1
    source = source.replace(old, "")
root.write_text(source)
target = project / "qr_writer/CMakeLists.txt"
source = target.read_text()
for old in ("set (TASK_NAME QrWriter)", 'PREFIX "qr_writer"', 'EIID              "qr_writer.${TASK_NAME}"'):
    assert source.count(old) == 1
source = source.replace("QrWriter", "ActronPiUi")
source = source.replace('PREFIX "qr_writer"', 'PREFIX "actron_pi_ui"')
source = source.replace('EIID              "qr_writer.${TASK_NAME}"', 'EIID              "actron_pi_ui.${TASK_NAME}"')
lines = source.splitlines()
assert sum("ZXing::ZXing" in line for line in lines) == 2
target.write_text("\n".join(line for line in lines if "ZXing::ZXing" not in line) + "\n")
PYEDIT
cat >>"$work/ui/qr_writer/CMakeLists.txt" <<'CMAKE'

target_sources(ActronPiUi PRIVATE src/ui-bridge.c)
target_include_directories(ActronPiUi SYSTEM PRIVATE "${QUICKJS_ROOT}")
target_link_libraries(ActronPiUi PRIVATE "${QUICKJS_ROOT}/kos-obj/libquickjs.a" m pthread)
CMAKE
export KOSCEDIR="$sdk" KOSCEVER=2.0.0.179
export PATH="$sdk/toolchain/bin:$PATH"
"$sdk/toolchain/bin/cmake" -S "$work/ui" -B "$work/ui/build" \
    -D CMAKE_TOOLCHAIN_FILE="$sdk/toolchain/share/toolchain-aarch64-kos.cmake" \
    -D QUICKJS_ROOT="$quickjs"
"$sdk/toolchain/bin/cmake" --build "$work/ui/build" --target ActronPiUi.kpa -j4
sha256sum "$work/ui/build/kpa/ActronPiUi.kpa"
python3 "$here/verify-ui-package.py" "$artifact" \
    "$work/ui/build/qr_writer/ActronPiUi.kpa/verify/unpack/ActronPiUi/v0.0.0" \
    "$work/ui/build/qr_writer/ActronPiUi.kpa/manifest/manifest.json"
