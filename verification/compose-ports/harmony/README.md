# HarmonyOS Compose experiment (Tencent ovCompose)

This opt-in experiment does not change Actron's normal Gradle, Kotlin or Compose
versions. Use it with [Tencent's official ovCompose sample](https://github.com/Tencent-TDS/ovCompose-sample)
at commit `ee4cb678ebb663cc7b2a79a520ec6a9a5c830c93`. Its version catalog pins
Kotlin `2.4.21-KBA-010`, ovCompose `1.6.1-KBA-007`, and the Gradle wrapper
`8.9`. The ArkTS host and bundled Compose/Skiko HARs remain from that revision.

There are three explicit modes:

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
- **Actron, single Kotlin runtime (`actron-klib`)**: the preferred experimental
  integration uses a matching KBA-built Actron core KLIB directly in the
  Compose binary. This avoids loading two Kotlin runtimes. It requires the
  pinned observed native smoke fixture from [#273](https://github.com/roman-n1/actron/pull/273)
  at `b88b054cd168d0e137aa8339801f6a825d26a95a`. The script validates the
  fixture hash, KLIB target/compiler/module metadata and resulting native
  exports; it rejects a second `libactron_smoke.so`. A matching manifest is
  a compatibility preflight, not a proof of source provenance or runtime.
  The actual Store, actions, event, cancellation and close logic are reused.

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
python3 -B "$fixture/build_ovcompose.py" --vendor vendor --output single --mode actron-klib \
  --actron-klib /absolute/path/to/ohos_arm64/actron-statechart.klib \
  --observed-source /absolute/path/to/actron-273/verification/native-host/NativeHostSmoke.kt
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
ARM64 ELF input. Single-runtime mode requires the matching OHOS KBA KLIB and observed source. Inspection needs GNU `readelf` (or a compatible tool supplied
via `--readelf`).

The vendor's `:composeApp:publishDebugBinariesToHarmonyApp` task must stage a
new `harmonyApp/entry/libs/arm64-v8a/libkn.so`. The build runner checks for a
little-endian AArch64 shared library and the exported ArkUI controller. In
Actron mode it also checks that the result records
`libactron_smoke.so` as `DT_NEEDED`. DevEco packages both from the same
`entry/libs/arm64-v8a` directory. Do not copy only `libkn.so` or use an
absolute build-host path to locate its dependency. In single-runtime mode,
`libkn.so` must instead contain the observed Actron export itself with no
second Actron DSO.

### Building the experimental KBA core input

Use a disposable source checkout at #273's pinned commit. The tested KBA
compiler is `2.4.21-KBA-010`, with Tencent coroutines `1.8.0-KBA-001`
and atomicfu `0.23.2-KBA-001`, each including its OHOS ARM64 cinterop KLIB.
Use the native-host compiler harness from #239's merge
(`0642c6d35a73eaf922e5e1a56a51d7dd3d10752c`) with the corresponding
`KONANC`, `COROUTINES_KLIB`, `ATOMICFU_KLIB`, `COROUTINES_INTEROP_KLIB` and
`ATOMICFU_INTEROP_KLIB` inputs. Keep `-Xpartial-linkage-loglevel=error`.
The input dependency API predates `ExperimentalForInheritanceCoroutinesApi`.
The successful isolated compatibility build removed only the import and
its `@OptIn` use in `actron/core/StoreImpl.kt` and
`actron/statechart/machine/MviPresentation.kt` under commonMain; no
executable code was changed. Do not remove these opt-ins from the normal
Actron source or claim compatibility with arbitrary versions. The harness
produces `build/native-host/ohos_arm64/actron-statechart.klib`. This is a
source compatibility probe, not a released library coordinate.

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

For the preferred single-runtime mode, pass the fresh DevEco packaging
native directory as well. This must be the actual build intermediate,
not a directory extracted from the package being verified. The exact
path depends on DevEco version; for the tested module it was
`entry/build/default/intermediates/stripped_native_libs/default/arm64-v8a`.

```sh
python3 -B "$fixture/build_ovcompose.py" --output single --mode actron-klib \
  --verify-hap "$HAP" --native-stage "$DEV_ECO_NATIVE_STAGE"
```

Single-runtime verification checks all five expected ARM64 shared libraries
(`libkn`, `libentry`, `libskia`, `libskikobridge`, `libc++_shared`) against
that packaging stage, requires the stage's `libkn.so` to match the fresh
Kotlin binary, and rejects a second Actron library, stale or extra native
entries, and relabelling an integrated binary as the counter control.
The output records component SHA-256s. It does not certify the
provenance of arbitrary caller-supplied packaging inputs or signature
verification, so use the actual fresh stage and the SDK signing tools.

The shared-library mode records the SHA-256 of the HAP and of both ARM64 libraries. It rejects
missing, duplicate, wrong-ABI, or changed libraries and keeps the counter control
separate from the Actron package. Use the debug build without stripping or
rewriting either staged library. This check is not signature verification.
The two build steps are separate. Verify the signed package on a
compatible HarmonyOS NEXT target. Record the OS build and architecture,
compiler/renderer versions, and both observable button results. An exported
library or a HAP alone is not target runtime proof.

### Observed target evidence (2026-12-25)

- OpenHarmony SDK native API 26 (`26.0.0.38`) verified. Fresh Tencent control
  native build and actual signed HAP installation/launch on Eclipse Oniro
  OpenHarmony 7.0.0.39 API 26 ARM64 passed. Two taps changed Compose's
  accessibility tree from `Runs: 0` to `Runs: 2`.
- The tested direct KLIB integration used a single `libkn.so` and normal
  SDK local signing; all five native libraries were present, and verification
  passed. On the same OpenHarmony guest, two actual taps produced exactly
  two native `Idle → Loading → Done` sequences with `Finished` observed,
  and the accessibility tree showed `Actron smoke passed`, `Runs: 1` then
  `Runs: 2`. The actual raster still showed stale `Runs: 0 / Running`; logs
  reported `eglMakeCurrent error`. An opaque-background control did not fix
  this. The visual test is **not** passed. The installed macOS QEMU provides
  software virtio-gpu, not `virtio-gpu-gl-pci`. Tencent has also reported
  [XComponent GL rendering problems on an Apple Silicon emulator](https://github.com/Tencent-TDS/ovCompose-sample/issues/8).
- See the [PR evidence](https://github.com/roman-n1/actron/pull/243) for the
  exact artifact and layout/log digests. Native state and Compose semantics
  are verified in the experimental guest. For the unmodified TEXTURE path,
  visual rendering is still unresolved.
- The separate [controlled renderer comparison](renderer-experiment.md) has
  now demonstrated visible Runs 0 → 1 → 2 with the same actual Actron core
  on OpenHarmony using an opt-in SURFACE HAR. The comparison does not change
  the default rendering path. A second visual run also exercised Material
  Button, Card, clipped Canvas progress and Checkbox. Three native ArkUI
  layers (BACK, FORE, TOUCHABLE) also rendered and received clicks. Full
  overlay/interop parity and Huawei HarmonyOS NEXT execution remain separate.
  No vendor binaries are committed and no production Actron target is advertised.

A separate [pinned Skiko compatibility witness](skiko-compatibility.md) covers
native text shaping (13 glyphs) and verified ICU conversions on the
same isolated OpenHarmony platform. It is opt-in and does not change this
smoke's default build.

The hosted job remains host-only (fixture preparation, SDK/KLIB validation).
It does not prove a native build, signed HAP or target execution.
