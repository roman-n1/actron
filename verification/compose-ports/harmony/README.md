# HarmonyOS Compose experiment (Tencent ovCompose)

This opt-in experiment does not change Actron's normal Gradle, Kotlin or Compose
versions. Use it with [Tencent's official ovCompose sample](https://github.com/Tencent-TDS/ovCompose-sample)
at commit `ee4cb678ebb663cc7b2a79a520ec6a9a5c830c93`. Its version catalog pins
Kotlin `2.4.21-KBA-010`, ovCompose `1.6.1-KBA-007`, and the Gradle wrapper
`8.9`. The ArkTS host and bundled Compose/Skiko HARs remain from that revision.

There are two distinct runs:

- **Counter control**: two taps must show `Runs: 0 → 1 → 2`. This checks
  Compose rendering, touch input, and recomposition, not Actron.
- **Actron**: build the real Actron Kotlin/Native smoke shared library for
  `ohos_arm64` with the observation C ABI from Actron [#241](https://github.com/roman-n1/actron/pull/241),
  then give that library to the fixture.
  The button runs it on a background dispatcher. Compose displays the phases
  emitted by the real state machine and increments only when the ordered phases
  are Idle → Loading → Done and the full native smoke returns success.
  Tap twice and check two successful runs. The counter control is not a fallback
  if Actron fails. No Kotlin objects cross the shared-library boundary.

Use a separate workspace with OpenHarmony SDK API 26 or newer. Point
`OHOS_SDK_HOME` at the SDK root containing `native/` (for example
`sdk/default/openharmony` in a compatible DevEco installation). This is
the native compiler prerequisite, not proof that the HAP can run on HarmonyOS NEXT.

```sh
git clone https://github.com/Tencent-TDS/ovCompose-sample.git vendor
git -C vendor checkout --detach ee4cb678ebb663cc7b2a79a520ec6a9a5c830c93
fixture=/absolute/path/to/this/directory
python3 -B "$fixture/build_ovcompose.py" --check-sdk
python3 -B "$fixture/build_ovcompose.py" --vendor vendor --output counter
python3 -B "$fixture/build_ovcompose.py" --vendor vendor --output probe --mode actron \
  --actron-library /absolute/path/to/ohos_arm64/libactron_smoke.so
```

The build runner checks the local SDK before cloning or invoking Gradle.
It uses the pinned sample's Gradle 8.9 wrapper by default. To use an already
verified distribution, pass `--gradle /absolute/path/to/gradle-8.9/bin/gradle`
(the [official binary ZIP checksum](https://gradle.org/release-checksums/)
is `d725d707bfabd4dfdc958c624003b3c80accc03f7037b5122c4b1d0ef15cecab`).

The standalone `prepare_ovcompose.py` helper remains available without the
SDK. Both routes remove the prebuilt vendor `libkn.so` so it cannot be confused
with output from the modified source. The build route uses the OHOS-only
configuration to avoid Android/iOS tooling and keeps the vendor OHOS
dependencies unchanged. The Actron mode refuses a missing or unsuitable
ARM64 ELF input. Inspection needs GNU `readelf` (or a compatible tool supplied
via `--readelf`).

The vendor's `:composeApp:publishDebugBinariesToHarmonyApp` task must stage a
new `harmonyApp/entry/libs/arm64-v8a/libkn.so`. The build runner checks for a
little-endian AArch64 shared library and the exported ArkUI controller. In
Actron mode it also checks that the result records
`libactron_smoke.so` as `DT_NEEDED`. DevEco packages both from the same
`entry/libs/arm64-v8a` directory. Do not copy only `libkn.so` or use an
absolute build-host path to locate its dependency.

Check `readelf --wide --dynamic` and `--dyn-syms` on both freshly built ELF
files. For symbol review, compare defined GLOBAL and WEAK symbols with DEFAULT
or PROTECTED visibility, paying particular attention to shared Kotlin/Native
runtime exports such as `Kotlin_*` and `Konan_*`. A duplicate merits explicit
review before a device run; absence of duplicates is not proof of safe
co-residency of the two runtimes. The original, unmodified vendor binary has
at least one such public symbol; it is not evidence about the probe output.

Then open the output checkout's `harmonyApp` with DevEco and build the debug HAP.
Verify it against the exact libraries staged by the Gradle step:

```sh
python3 -B "$fixture/build_ovcompose.py" --output probe --mode actron --verify-hap "$HAP"
```

This records the SHA-256 of the HAP and of both ARM64 libraries. It rejects
missing, duplicate, wrong-ABI, or changed libraries and keeps the counter control
separate from the Actron package. Use the debug build without stripping or
rewriting either staged library. This check is not signature verification.
The two build steps are separate. Verify the signed package on a
compatible HarmonyOS NEXT target. Record the OS build and architecture,
compiler/renderer versions, and both observable button results. An exported
library or a HAP alone is not target runtime proof.

**Evidence so far:** preparation tests on the pinned checkout confirmed that
the control uses the changed controller and lacks the old native binary, and
that Actron setup refuses missing or unsuitable input. The original vendor
Gradle run reached dependency resolution on the cloud, then stopped at
`com.android.application:8.5.2`; no modified `libkn.so` or HAP was verified.
The isolated OHOS Gradle build reached native interop; in the hosted test the
pinned compiler reported `OHOS sysroot is not available`. The PR's lightweight
hosted job only tests fixture preparation and the SDK preflight. Run the full
build on a host with the required SDK; a green preparation job does not say
anything about native linking, HAP packaging or the target runtime.
