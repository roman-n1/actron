#!/usr/bin/env bash
set -euo pipefail

if [[ $# != 4 ]]; then
    echo "usage: $0 QEMU_SDK_ROOT QUICKJS_ROOT VERIFIED_UI_ARTIFACT NEW_SCRATCH_DIRECTORY" >&2
    exit 2
fi
here=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
sdk=$(realpath -- "$1")
quickjs=$(realpath -- "$2")
artifact=$(realpath -- "$3")
work=$(realpath -m -- "$4")
[[ -f "$sdk/toolchain/share/toolchain-aarch64-kos.cmake" ]]
[[ -f "$quickjs/kos-obj/libquickjs.a" ]]
mkdir -- "$work"
# Vendor Hello is an emulator-only executable test control. No graphical stack,
# device provisioning, or modification of the vendor example's policy.
cp -a -- "$sdk/examples/hello" "$work/hello"
native="$work/hello/hello/src"
cp -- "$here/bridge-contract.c" "$native/hello.c"
cp -- "$here/ui-bridge.c" "$here/ui-bridge.h" "$native/"
python3 "$here/embed-ui.py" "$artifact" "$native/actron-ui-js.h"
cat >>"$work/hello/hello/CMakeLists.txt" <<'CMAKE'

target_sources (Hello PRIVATE src/ui-bridge.c)
target_include_directories (Hello SYSTEM PRIVATE "${QUICKJS_ROOT}")
target_link_libraries (Hello PRIVATE "${QUICKJS_ROOT}/kos-obj/libquickjs.a" m pthread)
CMAKE
export KOSCEDIR="$sdk" KOSCEVER=2.0.0.179
export PATH="$sdk/toolchain/bin:$PATH"
"$sdk/toolchain/bin/cmake" -S "$work/hello" -B "$work/hello/build" \
    -D CMAKE_TOOLCHAIN_FILE="$sdk/toolchain/share/toolchain-aarch64-kos.cmake" \
    -D QUICKJS_ROOT="$quickjs"
"$sdk/toolchain/bin/cmake" --build "$work/hello/build" --target qemu -j4
python3 - "$sdk" "$work" <<'PY'
from pathlib import Path
import os
import select
import signal
import subprocess
import sys
import time

sdk, work = map(Path, sys.argv[1:3])
cmd = [
    str(sdk / "toolchain/qemu/bin/qemu-system-aarch64"),
    "-m", "2048", "-machine", "virt,gic-version=3,highmem=on,highmem-ecam=off",
    "-cpu", "cortex-a55", "-nographic", "-monitor", "none", "-smp", "4",
    "-device", "rtl8139,netdev=net0", "-netdev", "user,id=net0,restrict=on",
    "-serial", "stdio", "-device", "sdhci-pci", "-device", "sd-card,drive=sdcard",
    "-drive", "file=rootfs.img,format=raw,if=none,id=sdcard",
    "-initrd", "vendor_romfs.romfs",
    "-kernel", str(sdk / "sysroot-aarch64-kos/share/minimal_kos/image"),
]
markers = [
    b"ACTRON KOS PI C Store: real timer and one event",
    b"ACTRON KOS PI C Store: reset cancels owned timer",
    b"ACTRON KOS PI C Store: close drains owned work; independent sessions passed",
]
success = b"[Hello.1] Executable completed with: exitStatus=ExitNormal, exitCode=0,"
proc = subprocess.Popen(
    cmd, cwd=work / "hello/build/einit", stdout=subprocess.PIPE,
    stderr=subprocess.STDOUT, start_new_session=True,
)
data = bytearray()
try:
    deadline = time.monotonic() + 600
    while time.monotonic() < deadline:
        if select.select([proc.stdout], [], [], 1)[0]:
            block = os.read(proc.stdout.fileno(), 65536)
            if not block:
                break
            data.extend(block)
            if (all(data.count(m) == 1 for m in markers) and success in data) or b"contract failed:" in data or b"Actron Pi UI JS error:" in data:
                break
        if proc.poll() is not None:
            break
finally:
    if proc.poll() is None:
        os.killpg(proc.pid, signal.SIGTERM)
        try:
            proc.wait(timeout=5)
        except subprocess.TimeoutExpired:
            os.killpg(proc.pid, signal.SIGKILL)
            proc.wait()
    (work / "guest-serial.log").write_bytes(data)
assert all(data.count(m) == 1 for m in markers), "missing or repeated KOS guest output"
assert success in data, "guest application did not exit successfully"
assert b"Actron Pi UI JS error:" not in data and b"contract failed:" not in data
for marker in markers:
    print(marker.decode())
PY
