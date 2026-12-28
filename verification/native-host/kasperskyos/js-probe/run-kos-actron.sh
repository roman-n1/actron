#!/usr/bin/env bash
set -euo pipefail

if [[ $# != 4 ]]; then
    echo "usage: $0 SDK_ROOT QUICKJS_ROOT ARTIFACT_DIRECTORY NEW_SCRATCH_DIRECTORY" >&2
    exit 2
fi
here=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
sdk=$(realpath -- "$1")
quickjs=$(realpath -- "$2")
artifact=$(realpath -- "$3")
work=$(realpath -m -- "$4")
[[ -f "$sdk/toolchain/share/toolchain-aarch64-kos.cmake" ]]
[[ -f "$quickjs/kos-obj/libquickjs.a" ]]
# A fresh directory avoids reusing an old generated header or disk image.
mkdir -- "$work"
(
    cd -- "$artifact"
    python3 - <<'PY'
from pathlib import Path
import hashlib

expected, name = Path("SHA256SUMS").read_text().split()
assert name == "actron-probe.js"
assert hashlib.sha256(Path(name).read_bytes()).hexdigest() == expected
print("Verified JS SHA-256:", expected)
PY
)
cp -a -- "$sdk/examples/hello" "$work/hello"
cp -- "$here/quickjs-kos-actron.c" "$work/hello/hello/src/hello.c"
python3 - "$artifact" "$work" <<'PY'
from pathlib import Path
import sys

artifact, work = map(Path, sys.argv[1:])
data = (artifact / "actron-probe.js").read_bytes()
assert data and b"\x00" not in data
header = work / "hello/hello/src/actron-js.h"
header.write_text(
    "static const char actron_js[] = {\n"
    + "".join(",".join(str(x) for x in data[i:i+24]) + ",\n"
              for i in range(0, len(data), 24))
    + "0};\n"
)
PY
cat >>"$work/hello/hello/CMakeLists.txt" <<'CMAKE'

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

sdk, work = map(Path, sys.argv[1:])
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
    b"ACTRON KOS JS RUN 1 Idle -> Loading -> Done; invalid Finish ignored; Finished observed",
    b"ACTRON KOS JS RUN 2 Idle -> Loading -> Done; invalid Finish ignored; Finished observed",
    b"KOS Actron JS passed, memory limit rejected oversized allocation",
]
proc = subprocess.Popen(
    cmd, cwd=work / "hello/build/einit", stdout=subprocess.PIPE,
    stderr=subprocess.STDOUT, start_new_session=True,
)
data = bytearray()
try:
    deadline = time.monotonic() + 120
    while time.monotonic() < deadline:
        if select.select([proc.stdout], [], [], 1)[0]:
            block = os.read(proc.stdout.fileno(), 65536)
            if not block:
                break
            data.extend(block)
            if all(data.count(m) == 1 for m in markers):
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
assert b"Actron JS exception:" not in data
for marker in markers:
    print(marker.decode())
PY
