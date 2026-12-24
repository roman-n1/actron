#!/usr/bin/env bash
# A bounded feasibility probe, NOT a supported Kotlin/Native target or a runtime test.
set -euo pipefail
: "${KOSCEDIR:?Set KOSCEDIR to the official KasperskyOS CE QEMU ARM64 SDK}"
: "${ACTRON_LINUX_ARM64_ARCHIVE:?Set to the real linux_arm64 Kotlin/Native static smoke archive}"
root=$(cd -- "$(dirname -- "$0")/.." && pwd)
case "$KOSCEDIR:$ACTRON_LINUX_ARM64_ARCHIVE" in
    /*:/*) ;;
    *) echo 'Use absolute SDK and archive paths' >&2; exit 2 ;;
esac
cc="$KOSCEDIR/toolchain/bin/aarch64-kos-clang"
cxx="$KOSCEDIR/toolchain/bin/aarch64-kos-clang++"
nm="$KOSCEDIR/toolchain/bin/aarch64-kos-nm"
readelf="$KOSCEDIR/toolchain/bin/aarch64-kos-readelf"
for tool in "$cc" "$cxx" "$nm" "$readelf"; do test -x "$tool"; done
test -s "$ACTRON_LINUX_ARM64_ARCHIVE"
"$cc" --version
"$cc" --version | grep -Fx 'Target: aarch64-unknown-kos'
# Verify archive exports the actual expected entry point. Do not stub missing symbols.
"$nm" --defined-only "$ACTRON_LINUX_ARM64_ARCHIVE" | grep -E '[[:space:]]T[[:space:]]actron_native_smoke$'
sha256sum "$ACTRON_LINUX_ARM64_ARCHIVE"
work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT
"$cc" -std=c17 -Wall -Wextra -Werror -c "$root/host.c" -o "$work/host.o"
"$readelf" -h "$work/host.o" | grep -E 'Machine:.*AArch64'
# Use the vendor C++ linker/runtime and its target sysroot. No Linux system
# libraries, compatibility shims, symbol suppression or package/security changes.
if "$cxx" -Wl,--error-limit=0 "$work/host.o" "$ACTRON_LINUX_ARM64_ARCHIVE" -pthread -lm -o "$work/actron-kos-probe"; then
    "$readelf" -l "$work/actron-kos-probe" | grep -F 'Requesting program interpreter: /lib/ld.elf_so.2'
    echo 'Link succeeded (not a runtime or packaging test).'
else
    echo 'LINK FAILED: the Linux ARM64 archive is not compatible with this KasperskyOS SDK toolchain.' >&2
    exit 1
fi
