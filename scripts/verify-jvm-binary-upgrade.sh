#!/usr/bin/env bash
set -euo pipefail

ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
PYTHON=${PYTHON:-python3}
: "${ACTRON_CONSUMER_JAVA11_HOME:?Set ACTRON_CONSUMER_JAVA11_HOME to a Java 11 home}"
JAVA11="$ACTRON_CONSUMER_JAVA11_HOME/bin/java"
BASELINE_GROUP=io.github.roman-n1
BASELINE=1.0.0-beta.4
CENTRAL=https://repo.maven.apache.org/maven2
value() { "$PYTHON" "$ROOT/verification/published-consumer/config.py" "$ROOT" "$1"; }
GROUP=$(value group)
VERSION=$(value version)
KOTLIN=$(value kotlin)
WORK=$(mktemp -d "${TMPDIR:-/tmp}/actron-jvm-binary-upgrade.XXXXXX")
trap 'rm -rf "$WORK"' EXIT

project="$ROOT/verification/jvm-binary-upgrade"
mkdir -p "$WORK/baseline" "$WORK/candidate"
cp "$project/"*.gradle.kts "$WORK/baseline/"
cp "$project/"*.gradle.kts "$WORK/candidate/"
# The candidate project has no source or compiled producer output to fall back to.
cp -R "$project/src" "$WORK/baseline/"
COMMON=(-Pprobe.kotlin="$KOTLIN" -Pprobe.java11="$JAVA11"
  --no-configuration-cache --max-workers=2 --no-daemon)
run() { "$ROOT/gradlew" -p "$1" "${COMMON[@]}" "${@:2}"; }

baseline=(-Pprobe.repository="$CENTRAL" -Pprobe.group="$BASELINE_GROUP" -Pprobe.version="$BASELINE")
run "$WORK/baseline" "${baseline[@]}" jar
frozen="$WORK/frozen-consumer.jar"
cp "$WORK/baseline/build/libs/actron-jvm-binary-upgrade.jar" "$frozen"
digest=$("$PYTHON" -c 'import hashlib,sys; print(hashlib.sha256(open(sys.argv[1],"rb").read()).hexdigest())' "$frozen")
chmod a-w "$frozen"
probe=(-Pprobe.jar="$frozen" -Pprobe.jarSha256="$digest")
printf 'Frozen consumer compiled against Maven Central %s:%s\n' "$BASELINE_GROUP" "$BASELINE"
run "$WORK/baseline" "${baseline[@]}" "${probe[@]}" runFrozenConsumer

"$ROOT/gradlew" -p "$ROOT" \
  :actron-statechart:publishKotlinMultiplatformPublicationToConsumerRepository \
  :actron-statechart:publishJvmPublicationToConsumerRepository \
  -Pactron.consumer.repository="$WORK/maven" --no-configuration-cache --max-workers=2 --no-daemon
module=actron-statechart-jvm
candidateJar="$WORK/maven/${GROUP//.//}/$module/$VERSION/$module-$VERSION.jar"
[[ -s "$candidateJar" ]]
printf 'Running the same consumer against the isolated candidate for %s\n' "$(git -C "$ROOT" rev-parse HEAD)"
run "$WORK/candidate" -Pprobe.repository="$WORK/maven" -Pprobe.group="$GROUP" -Pprobe.version="$VERSION" \
  -Pprobe.candidateJar="$candidateJar" "${probe[@]}" runFrozenConsumer

# A second independently compiled caller exercises Decompose/Essenty ABI and real retained
# Store lifecycle. Reuse the already staged StateChart publication, never Central as fallback.
adapter="$project/decompose"
mkdir -p "$WORK/decompose-baseline" "$WORK/decompose-candidate"
cp "$project/settings.gradle.kts" "$adapter/build.gradle.kts" "$WORK/decompose-baseline/"
cp "$project/settings.gradle.kts" "$adapter/build.gradle.kts" "$WORK/decompose-candidate/"
cp -R "$adapter/src" "$WORK/decompose-baseline/"
run "$WORK/decompose-baseline" "${baseline[@]}" jar
adapterFrozen="$WORK/frozen-decompose.jar"
cp "$WORK/decompose-baseline/build/libs/actron-jvm-binary-upgrade.jar" "$adapterFrozen"
adapterDigest=$("$PYTHON" -c 'import hashlib,sys; print(hashlib.sha256(open(sys.argv[1],"rb").read()).hexdigest())' "$adapterFrozen")
chmod a-w "$adapterFrozen"
adapterProbe=(-Pprobe.jar="$adapterFrozen" -Pprobe.jarSha256="$adapterDigest")
run "$WORK/decompose-baseline" "${baseline[@]}" "${adapterProbe[@]}" \
  -Pprobe.decompose=3.5.0 -Pprobe.essenty=2.5.0 runFrozenConsumer

"$ROOT/gradlew" -p "$ROOT" \
  :actron-persistence:publishKotlinMultiplatformPublicationToConsumerRepository \
  :actron-persistence:publishJvmPublicationToConsumerRepository \
  :actron-decompose:publishKotlinMultiplatformPublicationToConsumerRepository \
  :actron-decompose:publishJvmPublicationToConsumerRepository \
  -Pactron.consumer.repository="$WORK/maven" --no-configuration-cache --max-workers=2 --no-daemon
# The Essenty version is intentionally checked at runtime against the chosen Decompose release.
# Revisit this pin when the dependency is upgraded, rather than silently accepting a new graph.
run "$WORK/decompose-candidate" -Pprobe.repository="$WORK/maven" -Pprobe.group="$GROUP" -Pprobe.version="$VERSION" \
  -Pprobe.staging="$WORK/maven" "-Pprobe.decompose=$(value decompose)" -Pprobe.essenty=2.7.1 \
  "${adapterProbe[@]}" runFrozenConsumer
