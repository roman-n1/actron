#!/usr/bin/env bash
# Package the real #241 static archive in a private shared library with a small C ABI.
set -euo pipefail

arch="${1:?x86_64 or aarch64}"
archive="${2:?absolute path to matching libactron_smoke.a from #241}"
output="${3:?absolute path to a directory for the shared library}"
[[ "$archive" == /* && "$output" == /* && -s "$archive" ]]
case "$arch" in
  x86_64) cross=x86_64-meego-linux-gnu-gcc; machine='Advanced Micro Devices X86-64' ;;
  aarch64) cross=aarch64-meego-linux-gnu-gcc; machine='AArch64' ;;
  *) exit 64 ;;
esac
image=hub.omp.ru/public/sdk-build-tools@sha256:eaa0b8a79550c31c706dc100a2f7635a360cfcfc126ce83ff8a8f1fce19d4f4c
command -v docker >/dev/null || { echo 'The Aurora SDK requires Docker.' >&2; exit 69; }
here=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
mkdir -p "$output"
docker pull --platform linux/amd64 "$image"
docker run --rm --network none --platform linux/amd64 \
  -v "$here:/bridge:ro" -v "$archive:/input/libactron_smoke.a:ro" -v "$output:/output" "$image" \
  /usr/bin/bash -euc '
    compiler="$1"
    machine="$2"
    library=/output/libactron_aurora_bridge.so
    "$compiler" -std=c11 -Wall -Wextra -Werror -pedantic -pthread -O2 -fPIC -shared \
      -Wl,--exclude-libs,ALL -Wl,--version-script=/bridge/bridge.map -Wl,--no-undefined \
      -Wl,-soname,libactron_aurora_bridge.so -o "$library" \
      /bridge/aurora_actron_bridge.c /input/libactron_smoke.a -lstdc++ -ldl -lm
    readelf -h "$library" | grep -F "$machine"
    symbols=$(nm -D --defined-only --format=posix "$library" | cut -d" " -f1 | sort)
    test "$symbols" = $'"'"'actron_aurora_bridge_poll\nactron_aurora_bridge_start'"'"'
    dynamic=$(readelf -d "$library")
    printf "%s\n" "$dynamic"
    grep -Eq "NEEDED.*\[libstdc\+\+\.so\.6\]" <<<"$dynamic"
    readelf --version-info "$library"
    if grep -Eq "libcrypt\\.so\\.1|libutil\\.so\\.1" <<<"$dynamic"; then
      echo "Unexpected host-only system dependency" >&2
      exit 1
    fi
  ' bridge "$cross" "$machine"
