#!/usr/bin/env bash
# Build the observing native fixture from an explicit Actron source checkout.
set -euo pipefail
checkout="${1:?Absolute Actron checkout}"
target="${2:?linux_x64 or linux_arm64}"
[[ "$checkout" == /* && -f "$checkout/verification/native-host/NativeHostSmoke.kt" ]]
case "$target" in
  linux_x64) export KLIB_ARCH=linuxx64 ;;
  linux_arm64) export KLIB_ARCH=linuxarm64 ;;
  *) exit 64 ;;
esac
export NATIVE_TARGET="$target"
here=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
cd "$checkout"
base=https://repo.maven.apache.org/maven2
deps=$(mktemp -d "${RUNNER_TEMP:-${TMPDIR:-/tmp}}/actron-native-deps.XXXXXXXX")
trap 'rm -rf -- "$deps"' EXIT
readarray -t versions < <(python3 - <<'PY'
import tomllib
with open("gradle/libs.versions.toml", "rb") as f:
    versions = tomllib.load(f)["versions"]
print(versions["kotlin"])
print(versions["coroutines"])
PY
)
kotlin_version="${versions[0]}"
coroutines_version="${versions[1]}"
fetch() {
  local url="$1" file="$2" digest
  curl -fsSL --retry 2 --connect-timeout 15 --max-time 240 "$url" -o "$file"
  digest=$(curl -fsSL --retry 2 --connect-timeout 15 --max-time 240 "$url.sha1")
  printf '%s  %s\n' "$digest" "$file" | sha1sum -c
}
coroutine_url="$base/org/jetbrains/kotlinx/kotlinx-coroutines-core-${KLIB_ARCH}/$coroutines_version/kotlinx-coroutines-core-${KLIB_ARCH}-$coroutines_version"
fetch "$coroutine_url.pom" "$deps/coroutines.pom"
atomicfu_version=$(python3 - "$deps/coroutines.pom" <<'PY'
import os
import sys
import xml.etree.ElementTree as ET
root = ET.parse(sys.argv[1]).getroot()
deps = root.findall("{*}dependencies/{*}dependency")
version, = [d.findtext("{*}version") for d in deps
            if d.findtext("{*}artifactId") == "atomicfu-" + os.environ["KLIB_ARCH"]]
print(version)
PY
)
fetch "$base/org/jetbrains/kotlin/kotlin-native-prebuilt/$kotlin_version/kotlin-native-prebuilt-$kotlin_version-linux-x86_64.tar.gz" "$deps/kotlin-native.tar.gz"
fetch "$coroutine_url.klib" "$deps/coroutines.klib"
fetch "$base/org/jetbrains/kotlinx/atomicfu-${KLIB_ARCH}/$atomicfu_version/atomicfu-${KLIB_ARCH}-$atomicfu_version.klib" "$deps/atomicfu.klib"
tar -xzf "$deps/kotlin-native.tar.gz" -C "$deps"
KONANC="$deps/kotlin-native-prebuilt-linux-x86_64-$kotlin_version/bin/konanc" \
COROUTINES_KLIB="$deps/coroutines.klib" \
ATOMICFU_KLIB="$deps/atomicfu.klib" \
bash "$here/compile-static.sh" "$checkout" "$NATIVE_TARGET"
