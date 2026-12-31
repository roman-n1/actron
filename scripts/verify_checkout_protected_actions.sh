#!/usr/bin/env bash
# Standalone checkout-only JVM P2 witness. Never publish or substitute normal dependencies.
set -euo pipefail

if [[ $# -lt 1 || $# -gt 3 ]]; then
  echo "Usage: $0 /path/to/existing/mcp-venv/bin/python [--mutations] [--ci-prewarm]" >&2
  exit 2
fi
mcp_python="$(cd "$(dirname "$1")" && pwd)/$(basename "$1")"
[[ -x "$mcp_python" ]]
shift
mutations=""
prewarm=""
for option in "$@"; do
  case "$option" in
    --mutations)
      if [[ -n "$mutations" ]]; then echo "Duplicate witness option" >&2; exit 2; fi
      mutations="$option" ;;
    --ci-prewarm)
      if [[ -n "$prewarm" || "${CI:-}" != "true" ]]; then echo "Prewarm is CI-only and cannot be repeated" >&2; exit 2; fi
      prewarm="$option" ;;
    *) echo "Unknown witness option" >&2; exit 2 ;;
  esac
done

root="$(git -C "$(dirname "$0")" rev-parse --show-toplevel)"
cd "$root"
fixture="$root/verification/inspector-action-transport-fixture"
revision="$(git rev-parse HEAD)"

# -B alone still reads valid-looking existing .pyc. Never let an untracked or
# stale bytecode file replace a pinned source (including SDK subprocesses).
# A fresh private directory remains empty because cache writes are disabled.
cache_root="$(mktemp -d "${TMPDIR:-/tmp}/actron-checkout-pycache.XXXXXXXX")"
export PYTHONPYCACHEPREFIX="$cache_root" PYTHONDONTWRITEBYTECODE=1
trap 'rm -rf -- "$cache_root"' EXIT

# The normal runtime built below must really be the exact committed revision's source.
# Do not hide dirty changes behind materialization from HEAD or rebaseline on artifact drift.
if ! git diff --exit-code HEAD -- actron-statechart/src/commonMain actron-statechart/src/jvmAndroidMain \
  verification/inspector-read-session/src tooling/actron-mcp/server.py \
  tooling/actron-mcp/metadata_group_source.py tooling/actron-mcp/metadata_tls_source.py \
  tooling/actron-mcp/display_source.py tooling/actron-mcp/receipt_validation.py tooling/actron-mcp/live_source.py \
  tooling/actron-mcp/verify_protected_consumer.py tooling/actron-mcp/verify_consumer.py \
  tooling/actron-mcp/requirements.txt gradle/libs.versions.toml gradle.properties \
  build-logic/nullability-policy verification/nullability-guard/src >/dev/null; then
  echo "Tracked protected source input differs from HEAD" >&2
  exit 2
fi

# git diff does not see untracked/ignored authored inputs. The ordinary Kotlin/Java
# compilation and Python imports must not silently consume any such source. These
# are actual source roots (not their sibling build directories); only harmless Finder
# metadata and the Python tool's explicit local cache/venv paths may be untracked.
python3 - <<'PY_INPUTS'
import subprocess
import sys

entries = subprocess.check_output([
    "git", "ls-files", "--others", "-z", "--",
    "actron-statechart/src/commonMain", "actron-statechart/src/jvmAndroidMain",
    "verification/inspector-read-session/src", "verification/nullability-guard/src",
    "tooling/actron-mcp",
]).split(b"\0")
for path in entries:
    if not path or path.endswith(b"/.DS_Store"):
        continue
    if path.startswith((b"tooling/actron-mcp/__pycache__/", b"tooling/actron-mcp/.venv/")):
        continue
    print("Untracked protected source input", file=sys.stderr)
    sys.exit(2)
PY_INPUTS

# The SDK is preinstalled locally (or by the existing CI read witness), never resolved here.
"$mcp_python" -B -c 'from importlib.metadata import version; from pathlib import Path; pinned=[line.split("==",1)[1] for line in Path("tooling/actron-mcp/requirements.txt").read_text().splitlines() if line.startswith("mcp==")]; assert pinned == [version("mcp")], "MCP SDK version differs from the checked-out pin"'

# Ordinary JAR and sources are built independently by the original root build.
# The same-name seam class pins are the reviewed static oracle, never generated here.
./gradlew --offline --max-workers=2 --no-parallel --no-configuration-cache \
  :actron-statechart:jvmJar :actron-statechart:jvmSourcesJar --console=plain
./gradlew -p build-logic --offline --max-workers=2 --no-parallel --no-configuration-cache \
  :nullability-policy:jar --console=plain
version="$(python3 - <<'PY'
from pathlib import Path
import re
values = [line.partition("=")[2].strip() for line in Path("gradle.properties").read_text().splitlines()
          if line.startswith("actron.fork.version=")]
assert len(values) == 1 and re.fullmatch(r"[A-Za-z0-9._-]+", values[0]), "Invalid Actron version"
print(values[0])
PY
)"
normal="$root/actron-statechart/build/libs/actron-statechart-jvm-$version.jar"
sources="$root/actron-statechart/build/libs/actron-statechart-jvm-$version-sources.jar"
guard="$root/build-logic/nullability-policy/build/libs/nullability-policy.jar"
[[ -f "$normal" && -f "$sources" && -f "$guard" ]]

snapshot="$(python3 "$fixture/materialize_runtime.py" --revision "$revision" --actions)"
cleanup() {
  PYTHONDONTWRITEBYTECODE=1 python3 - "$fixture" "$snapshot" <<'PY'
import sys, shutil
from pathlib import Path
sys.path.insert(0, sys.argv[1])
from materialize_runtime import private_root
root = private_root(Path(sys.argv[2]))
assert root.name.startswith("actron-checkout-runtime-")
shutil.rmtree(root)
PY
}
trap 'cleanup; rm -rf -- "$cache_root"' EXIT

if [[ "$prewarm" == "--ci-prewarm" ]]; then
  # CI's cold Gradle cache must resolve the actual standalone compiler, runtime and
  # ordinary-consumer dependencies from their existing pinned project configuration.
  # The graph witness excludes ordinary Actron modules and all publication tasks.
  # No pin or source is refreshed. The complete witness below still runs offline.
  ./gradlew -p "$fixture" --max-workers=2 --no-parallel --no-configuration-cache \
    :host:verifyRuntimeGraph :host:jar :runtime:jvmJar \
    -Pfixture.actions=on -Pfixture.revision="$revision" -Pfixture.sourceRoot="$snapshot" \
    -Pfixture.guardJar="$guard" -Pfixture.normalRuntimeJar="$normal" \
    -Pfixture.normalSourcesJar="$sources" -Pfixture.mcpPython="$mcp_python"
  ./gradlew -p "$fixture/ordinary-consumer" --max-workers=2 --no-parallel --no-configuration-cache \
    :verifyOrdinaryConsumer -Pfixture.normalRuntimeJar="$normal" \
    -Pfixture.debugRuntimeJar="$fixture/runtime/build/libs/runtime-jvm-0.local.jar" \
    -Pfixture.guardJar="$guard"
fi

./gradlew -p "$fixture" --offline --max-workers=2 --no-parallel --no-configuration-cache \
  :host:verifyPackagedRuntime :host:verifyProtectedActionTransport \
  -Pfixture.actions=on -Pfixture.revision="$revision" -Pfixture.sourceRoot="$snapshot" \
  -Pfixture.guardJar="$guard" -Pfixture.normalRuntimeJar="$normal" \
  -Pfixture.normalSourcesJar="$sources" -Pfixture.mcpPython="$mcp_python"
./gradlew -p "$fixture/ordinary-consumer" --offline --max-workers=2 --no-parallel --no-configuration-cache \
  :verifyOrdinaryConsumer -Pfixture.normalRuntimeJar="$normal" \
  -Pfixture.debugRuntimeJar="$fixture/runtime/build/libs/runtime-jvm-0.local.jar" \
  -Pfixture.guardJar="$guard"
(
  cd "$fixture"
  PYTHONDONTWRITEBYTECODE=1 python3 -m unittest -v test_materialize_runtime
  "$mcp_python" -B -m unittest -v test_action_source
  "$mcp_python" -B verify_adapter_mutants.py
)
if [[ "$mutations" == "--mutations" ]]; then
  python3 "$fixture/verify_mutants.py" --guard-jar "$guard" --normal-runtime "$normal" --normal-sources "$sources"
  python3 "$fixture/verify_transport_mutants.py" --guard-jar "$guard" --normal-runtime "$normal" \
    --normal-sources "$sources" --mcp-python "$mcp_python"
fi
