#!/usr/bin/env bash
# Isolated release-RPM build; requires a Docker-enabled x86_64 Linux host, JDK 17, Git LFS and network.
set -euo pipefail

src_pin=a5958017fc2acb4eaa7920d79199cd8ebb1a8689
maven_pin=990a2502e42bbdbbceab7afd9d5ab743f084a231
sdk_registry=hub.omp.ru/public/sdk-build-tools
sdk_digest=sha256:eaa0b8a79550c31c706dc100a2f7635a360cfcfc126ce83ff8a8f1fce19d4f4c
sdk_tag=actron-aurora-build-tools:pinned-5.2.1
gradle_zip_sha=bd71102213493060956ec229d946beee57158dbd89d0e62b91bca0fa2c5f3531
arch="${1:-x86_64}"
out="${2:?Give an absolute directory for the signed RPM}"
bridge="${3:-}"
actron="${4:-}"
if [[ -n "$bridge" ]]; then
  [[ "$bridge" == /* && -s "$bridge" && "$actron" =~ ^[0-9a-f]{40}$ ]]
  rpm_id=io.github.romann1.ActronComposeSmoke
  mode=compose-real-actron
  entry=actron/AuroraActronSmoke.kt
else
  [[ -z "$actron" ]]
  rpm_id=io.github.romann1.ActronComposeControl
  mode=compose-control-no-actron
  entry=AuroraComposeControl.kt
fi
case "$arch" in
  x86_64) x64=true; arm64=false ;;
  aarch64) x64=false; arm64=true ;;
  *) echo "Unsupported RPM architecture: $arch" >&2; exit 64 ;;
esac
test "$(uname -m)" = x86_64
command -v docker >/dev/null || { echo "Docker Engine is required by Aurora Build and is absent." >&2; exit 69; }
docker info >/dev/null
git lfs version
java -version 2>&1 | grep -Eq 'version "17[."]'
if [[ "$out" != /* ]]; then
  echo 'The output directory must be absolute.' >&2
  exit 64
fi
mkdir -p "$out"

here=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
work=$(mktemp -d "${RUNNER_TEMP:-${TMPDIR:-/tmp}}/aurora-compose.XXXXXXXX")
trap 'rm -rf -- "$work"' EXIT
source="$work/student-box"
export HOME="$work/home" GRADLE_USER_HOME="$work/gradle"
export JAVA_TOOL_OPTIONS="-Duser.home=$HOME"
mkdir -p "$HOME/.m2"
maven="$HOME/.m2/repository"

git clone -q --filter=blob:none --no-checkout \
  https://hub.mos.ru/auroraos/kotlin-multiplatform/examples/student-box.git "$source"
git -C "$source" checkout -q --detach "$src_pin"
test "$(git -C "$source" rev-parse HEAD)" = "$src_pin"

export GIT_LFS_SKIP_SMUDGE=1
git clone -q --no-checkout --depth 1 --single-branch --branch aurora-0.0.6 \
  https://hub.mos.ru/auroraos/kotlin-multiplatform/aurora-maven.git "$maven"
git -C "$maven" lfs install --local
git -C "$maven" sparse-checkout set androidx app co com io media org ru 3rd_party/maliit-glib
git -C "$maven" checkout -q --detach "$maven_pin"
test "$(git -C "$maven" rev-parse HEAD)" = "$maven_pin"
unset GIT_LFS_SKIP_SMUDGE
git -C "$maven" lfs pull --include='*.klib,3rd_party/maliit-glib/**' --exclude=''
# Fail early if the expected binary payload is still a Git LFS pointer.
file "$maven/3rd_party/maliit-glib/$arch/libmaliit-glib.so.0.99.1" | grep -q ELF
test -s "$maven/ru/auroraos/kmp/shared-library/shared-library/0.0.1/shared-library-0.0.1.jar"

docker pull --platform linux/amd64 "$sdk_registry@$sdk_digest"
docker tag "$sdk_registry@$sdk_digest" "$sdk_tag"
if [[ -n "$bridge" ]]; then
  install -Dm644 "$bridge" "$source/composeApp/assets/$arch/libactron_aurora_bridge.so"
fi
python3 - "$source/composeApp/build.gradle.kts" "$sdk_tag" "$rpm_id" "$mode" <<'PY'
from pathlib import Path
import sys
p=Path(sys.argv[1])
s=p.read_text()
needle='auroraBuild {'
assert s.count(needle) == 1
s=s.replace(needle, needle+'\n    sdk { image.set("'+sys.argv[2]+'") }')
needle='        id.set("ru.auroraos.box")'
assert s.count(needle) == 1
rpm_settings = f'        id.set("{sys.argv[3]}")\n        sign.set(false)'
if sys.argv[4] == 'compose-real-actron':
    rpm_settings += '''
        extraFiles {
            from { arch -> file("assets/${arch.key}/libactron_aurora_bridge.so") } into
                "%{_datadir}/%{name}/lib/libactron_aurora_bridge.so"
        }
'''.rstrip()
s=s.replace(needle, rpm_settings)
p.write_text(s)
PY
cp "$here/$entry" "$source/composeApp/src/auroraMain/kotlin/ru/auroraos/box/Main.kt"
# The checked-in sample wrapper JAR does not match Gradle's published 8.14.3
# checksum. Use the vendor-requested VERSION but the official distribution.
gradle_zip="$work/gradle-8.14.3-bin.zip"
curl --fail --location --silent --show-error --retry 2 --max-time 180 \
  https://services.gradle.org/distributions/gradle-8.14.3-bin.zip -o "$gradle_zip"
printf '%s  %s\n' "$gradle_zip_sha" "$gradle_zip" | sha256sum -c
unzip -q "$gradle_zip" -d "$work"

cd "$source"
"$work/gradle-8.14.3/bin/gradle" --no-daemon --no-configuration-cache --console=plain --max-workers=2 \
  :composeApp:buildReleasePipeline -PbuildVariant=aurora "-Px64Enable=$x64" "-Parm64Enable=$arm64"

mapfile -t rpms < <(find "$source/composeApp/build/rpm/release" -type f -name "$rpm_id-*.$arch.rpm" ! -name '*debuginfo*' ! -name '*debugsource*')
test "${#rpms[@]}" -eq 1
pkg=$(basename -- "${rpms[0]}")
pack="$work/package"
mkdir -p "$pack/RPMS"
cp "${rpms[0]}" "$pack/RPMS/$pkg"
# No arguments: use the SDK image's bundled Regular development signer on RPMS/*.
# Passing a package as an argument forwards it to rpmsign-external, which needs --key.
docker run --rm --network none --platform linux/amd64 -v "$pack:/sources" -w /sources "$sdk_tag" \
  /usr/bin/bash -euc '
    apptool sign
    apptool validate -p regular "RPMS/$1"
    if [[ "$2" == compose-real-actron ]]; then
      listings=$(rpm -qpl "RPMS/$1")
      grep -Fx "/usr/share/io.github.romann1.ActronComposeSmoke/lib/libactron_aurora_bridge.so" <<<"$listings"
    fi
  ' sign "$pkg" "$mode"
if cmp -s "${rpms[0]}" "$pack/RPMS/$pkg"; then
  echo "SDK signing did not change the RPM." >&2
  exit 1
fi
cp "$pack/RPMS/$pkg" "$out/$pkg"
printf 'sample=%s\nmaven=%s\nsdk=%s\narch=%s\nmode=%s\n' \
  "$src_pin" "$maven_pin" "$sdk_digest" "$arch" "$mode" >"$out/provenance.txt"
if [[ -n "$actron" ]]; then
  printf 'actron=%s\n' "$actron" >>"$out/provenance.txt"
fi
sha256sum "$out/$pkg"

