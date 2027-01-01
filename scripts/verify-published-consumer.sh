#!/usr/bin/env bash
set -euo pipefail
ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
TARGET=${1:-jvm}
PYTHON=${PYTHON:-python3}
CONSUMER_ROOT=${ACTRON_CONSUMER_PROJECT:-$ROOT}
CONSUMER_WRAPPER="$CONSUMER_ROOT/gradlew"
if [[ "$CONSUMER_ROOT" != "$ROOT" ]]; then
  CONSUMER_WRAPPER=$(cd "$CONSUMER_ROOT" && pwd)/gradlew
fi
MATRIX="$ROOT/verification/published-consumer/platforms.py"
# The release-content gate itself must discriminate binary leaks before it judges publications.
(cd "$ROOT/verification/published-consumer" && "$PYTHON" -m unittest test_release_boundary test_verify_central_staging test_headless_execution)
# Exercise the exact parser in the invoking Bash; native Windows Python must not resolve another shell.
(source "$ROOT/verification/published-consumer/test_headless_selection.sh")
HEADLESS=false
case "$TARGET" in
  jvm) PUBLICATIONS=(Jvm); TASKS=(:app:jvmTest :tooling:jvmTest) ;;
  android) PUBLICATIONS=(Android); TASKS=(:app:compileAndroidMain :tooling:compileAndroidMain) ;;
  js) PUBLICATIONS=(Js); TASKS=(:app:compileKotlinJs :tooling:compileKotlinJs) ;;
  wasm) PUBLICATIONS=(WasmJs); TASKS=(:app:compileKotlinWasmJs :tooling:compileKotlinWasmJs) ;;
  ios) PUBLICATIONS=(IosArm64 IosSimulatorArm64); TASKS=(:app:compileKotlinIosArm64 :app:compileKotlinIosSimulatorArm64 :tooling:compileKotlinIosArm64 :tooling:compileKotlinIosSimulatorArm64) ;;
  *)
    headless_config=$("$PYTHON" "$MATRIX" "$TARGET")
    source "$ROOT/scripts/published-consumer-headless.sh"
    select_headless_consumer "$TARGET" "$headless_config"
    HEADLESS=true
    PUBLICATIONS=("$publication")
    ;;
esac
WORK=$(mktemp -d "${TMPDIR:-/tmp}/actron-published-consumer.XXXXXX")
trap 'rm -rf "$WORK"' EXIT
# Read the actual publishing coordinates and plugin versions, without duplicating release values.
value() { "$PYTHON" "$ROOT/verification/published-consumer/config.py" "$ROOT" "$1"; }
consumer_value() {
  if [[ "$CONSUMER_ROOT" == "$ROOT" ]]; then
    value "$1"
  else
    "$PYTHON" "$ROOT/verification/published-consumer/config.py" "$CONSUMER_ROOT" "$2"
  fi
}
GROUP=$(value group)
VERSION=$(value version)
MODULES=(actron-decompose actron-statechart actron-compose actron-test actron-persistence actron-timetravel actron-timetravel-compose)
if [[ "$HEADLESS" == true ]]; then MODULES=("${HEADLESS_MODULES[@]}"); fi
case "$TARGET" in
  jvm) MODULES+=(actron-diagnostics-sdk) ;;
  android) MODULES+=(actron-diagnostics-sdk actron-diagnostics-crashlytics) ;;
esac
PUBLISH_TASKS=(:actron-bom:publishMavenPublicationToConsumerRepository)
for module in "${MODULES[@]}"; do
  for publication in KotlinMultiplatform "${PUBLICATIONS[@]}"; do
    PUBLISH_TASKS+=(":$module:publish${publication}PublicationToConsumerRepository")
  done
done
"$ROOT/gradlew" -p "$ROOT" "${PUBLISH_TASKS[@]}" -Pactron.consumer.repository="$WORK/maven" --no-configuration-cache --max-workers=2 --no-daemon
"$PYTHON" "$ROOT/verification/published-consumer/verify_metadata.py" "$WORK/maven" "$GROUP" "$VERSION" "$TARGET"
PROPERTIES=(-Pconsumer.repository="$WORK/maven" -Pconsumer.group="$GROUP" -Pconsumer.version="$VERSION" -Pconsumer.target="$TARGET"
  -Pconsumer.kotlin="$(consumer_value kotlin kotlin)" -Pconsumer.agp="$(consumer_value agp android-gradlePlugin)" -Pconsumer.compose="$(consumer_value compose-multiplatform composeMultiplatform)" -Pconsumer.coroutines="$(consumer_value coroutines kotlinxCoroutinesCore)"
  -Pconsumer.compileSdk="$(consumer_value android-compileSdk android-compileSdk)")
if [[ "$TARGET" == jvm ]]; then
  if [[ -n "${ACTRON_CONSUMER_JAVA11_HOME:-}" ]]; then
    PROPERTIES+=(-Pconsumer.java11.home="$ACTRON_CONSUMER_JAVA11_HOME")
  elif [[ "${CI:-}" == true ]]; then
    printf 'JVM consumer CI requires ACTRON_CONSUMER_JAVA11_HOME; Java 11 execution must not be skipped\n' >&2
    exit 1
  else
    printf 'Java 11 home not supplied; local smoke uses the Gradle runtime (CI executes on Java 11)\n'
  fi
fi
mkdir -p "$WORK/positive" "$WORK/negative"
# Compile the exact Kotlin examples shown to new users.
readme_example() {
  awk -v marker="$1" '$0 == "<!-- " marker " -->" { found=1; next }
       found && /^```kotlin$/ { code=1; next }
       code && /^```$/ { done=1; exit }
       code { print }
       END { if (!done || !code) exit 1 }' "$ROOT/README.md"
}
readme_example compiled-quick-start > "$WORK/positive/ReadmeCounter.kt"
readme_example compiled-counter-definition > "$WORK/positive/ReadmeCounterDefinition.kt"
readme_example compiled-screen-state > "$WORK/positive/ReadmeScreenState.kt"
cp "$WORK/positive/ReadmeScreenState.kt" "$WORK/negative/"
if [[ "$HEADLESS" == true ]]; then
  modules=$(IFS=,; echo "${MODULES[*]}")
  if [[ "$execution" == test && "${CI:-}" == true ]]; then
    PROPERTIES+=(-Pconsumer.headlessTestResults="$WORK/test-results")
  fi
  "$CONSUMER_WRAPPER" -p "$ROOT/verification/published-consumer" "${PROPERTIES[@]}" -Pconsumer.headless=true \
    -Pconsumer.modules="$modules" -Pconsumer.contractSources="$WORK/positive" "${TASKS[@]}" --no-configuration-cache --max-workers=2 --no-daemon
  if [[ "$execution" == test && "${CI:-}" == true ]]; then
    "$PYTHON" "$ROOT/verification/published-consumer/verify_headless_execution.py" "$WORK/test-results" "$TARGET"
  fi
  printf 'Published consumer verification passed: %s (%s:%s)\n' "$TARGET" "$GROUP" "$VERSION"
  exit 0
fi
cp "$ROOT/verification/published-consumer/contracts/PositiveContracts.kt" "$WORK/positive/"
cp "$ROOT/verification/published-consumer/contracts/"*.kt "$WORK/negative/"
"$CONSUMER_WRAPPER" -p "$ROOT/verification/published-consumer" "${PROPERTIES[@]}" -Pconsumer.contractSources="$WORK/positive" "${TASKS[@]}" verifyPublishedGraphs --no-configuration-cache --max-workers=2 --no-daemon
# The optional telemetry adapters are tested above; a normal strict release has neither
# those dependencies nor developer tooling. Resolve its actual runtime graph and compile it.
case "$TARGET" in
  jvm) STRICT_TASK=:app:jvmTest ;;
  android) STRICT_TASK=:app:compileAndroidMain ;;
  *) STRICT_TASK= ;;
esac
if [[ -n "$STRICT_TASK" ]]; then
  "$CONSUMER_WRAPPER" -p "$ROOT/verification/published-consumer" "${PROPERTIES[@]}" \
    -Pconsumer.contractSources="$WORK/positive" -Pconsumer.includeTelemetry=false \
    "$STRICT_TASK" verifyPublishedGraphs --no-configuration-cache --max-workers=2 --no-daemon
fi
# Android's ordinary APK and developer-only APK must consume the very same staged
# Maven coordinates above. Do not let a local project substitute for the release library.
if [[ "$TARGET" == android ]]; then
  sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
  apkanalyzer=${ACTRON_APKANALYZER:-}
  if [[ -z "$apkanalyzer" ]]; then
    apkanalyzer=$(command -v apkanalyzer || true)
    apkanalyzer=${apkanalyzer:-"$sdk/cmdline-tools/latest/bin/apkanalyzer"}
  fi
  if [[ ! -x "$apkanalyzer" ]]; then
    printf 'Android APK exclusion verification requires Android SDK apkanalyzer; set ACTRON_APKANALYZER\n' >&2
    exit 1
  fi
  APK_REPORTS="$ROOT/verification/published-consumer/build/reports/inspector-android"
  mkdir -p "$APK_REPORTS"
  INSPECTOR_PROPERTIES=(-Pactron.inspector.androidWitness=on -Pactron.inspector.publishedRepository="$WORK/maven")
  "$ROOT/gradlew" -p "$ROOT" "${INSPECTOR_PROPERTIES[@]}" \
    :inspector-android-consumer:assembleDebug :inspector-android-consumer:assembleRelease \
    :inspector-android-consumer:verifyPublishedReleaseGraph --no-configuration-cache --max-workers=2 --no-daemon
  for variant in debug release; do
    "$ROOT/gradlew" -p "$ROOT" "${INSPECTOR_PROPERTIES[@]}" :inspector-android-consumer:dependencies \
      --configuration "${variant}RuntimeClasspath" --no-configuration-cache --max-workers=2 --no-daemon \
      > "$APK_REPORTS/$variant-classpath.txt"
  done
  APK_ROOT="$ROOT/verification/inspector-android-consumer/build/outputs/apk"
  "$PYTHON" "$ROOT/tooling/actron-mcp/verify_protected_android_consumer.py" \
    --adb "$sdk/platform-tools/adb" --apkanalyzer "$apkanalyzer" \
    --debug "$APK_ROOT/debug/inspector-android-consumer-debug.apk" \
    --release "$APK_ROOT/release/inspector-android-consumer-release.apk" \
    --debug-classpath "$APK_REPORTS/debug-classpath.txt" --release-classpath "$APK_REPORTS/release-classpath.txt" \
    --published-group "$GROUP" --published-version "$VERSION" --packaging-only \
    | tee "$APK_REPORTS/package-verification.txt"
fi
if [[ "$TARGET" == jvm ]]; then
  REPORTS="$ROOT/verification/published-consumer/build/reports/contracts"
  mkdir -p "$REPORTS"
  if "$CONSUMER_WRAPPER" -p "$ROOT/verification/published-consumer" "${PROPERTIES[@]}" -Pconsumer.contractSources="$WORK/negative" :app:compileKotlinJvm --no-configuration-cache --max-workers=2 --no-daemon > "$REPORTS/negative-compile.log" 2>&1; then
    printf 'Forbidden adapter DSL compiled successfully; contract verification failed\n' >&2
    exit 1
  fi
  "$PYTHON" "$ROOT/verification/published-consumer/verify_negative.py" "$WORK/negative/NegativeContracts.kt" "$REPORTS/negative-compile.log"
fi
printf 'Published consumer verification passed: %s (%s:%s)\n' "$TARGET" "$GROUP" "$VERSION"
