# Pinned Skiko compatibility witness (experimental)

The Tencent ovCompose sample at ee4cb678ebb663cc7b2a79a520ec6a9a5c830c93
uses Kotlin 2.4.21-KBA-010, Compose 1.6.1-KBA-007, and resolves
Skiko 0.7.97-KBA-002. The packaged Skia contains ICU 69.1. The native
runtime's ordinary Actron smoke does not exercise every Skiko function.

Two target failures were reproduced independently on an isolated
OpenHarmony 7.0.0.39 ARM64 emulator: one in the constructor of
TextBlobBuilderRunHandler and one in the lazy default-language path of
Shaper.shape with a Kotlin RunHandler. The actual calls in libkn pointed
to absent native symbol names. The pinned bridge exports the same
TextBlobBuilder operations with a shaper prefix while the KBA KLIB expects
names without it; the Skia ICU library exports the same two ICU functions
without the _skiko suffix.

The verification adapter forwards exactly these five functions to the real
native implementations, with no synthetic text or locale and no second
Kotlin or ICU runtime. The ABI is documented by upstream
[Skiko v0.7.97 TextBlobBuilderRunHandler.cc](https://github.com/JetBrains/skiko/blob/v0.7.97/skiko/src/nativeJsMain/cpp/shaper/TextBlobBuilderRunHandler.cc),
[types.h](https://github.com/JetBrains/skiko/blob/v0.7.97/skiko/src/nativeJsMain/cpp/types.h)
and [ICU 69.1 uloc.h](https://github.com/unicode-org/icu/blob/release-69-1/icu4c/source/common/unicode/uloc.h).
The installed SDK's ICU declarations have the same signatures. The adapter
checks the precise provider and ICU version when called; any mismatch fails
the **verification fixture**, not a released Actron application.

Use the same pinned inputs as build_ovcompose.py, with an explicit
opt-in verification entry point:

    python3 -B verification/compose-ports/harmony/skiko_compat.py \
      --sdk /path/to/ohos26 --vendor /path/to/ovCompose-sample \
      --output /new/path/text-shaping \
      --actron-klib /path/to/actron-statechart.klib \
      --observed-source /path/to/NativeHostSmoke.kt \
      --gradle /path/to/gradle-8.9/bin/gradle \
      --readelf /path/to/ohos26/native/llvm/bin/llvm-readelf

The helper accepts only exact supplier fingerprints and checks the actual
resolved KLIB before linking. It verifies the five new aliases, a concrete
locale test entry point, six real supplier imports, and direct links to the
two packaged libraries. It does not publish an artifact or
change the default smoke build. Package the new libkn and API header into
the separately verified SURFACE renderer project, verifying the HAP's actual
native members and using a normal local test profile. Run Shape locale,
Run Actron, Shape locale. The expected result is 13 shaped glyphs, verified
native locale conversion, and one actual Idle → Loading → Done cycle in the
same process. The native handler is instantiated, checked for an empty blob
and closed; its deliberately unsupported generic Kotlin callbacks are not
invoked. The third-party RunHandler's nullable callback types are not
introduced into authored Kotlin. Instead a C ABI test calls both ICU aliases,
validates the actual default locale and a known en_US → en-US conversion,
and exposes a concrete integer status through Kotlin/Native cinterop.

This is scoped experimental compatibility evidence, not a released
library target or proof of arbitrary Skiko functions, text scripts,
accessibility or a physical Huawei HarmonyOS NEXT device.

## Initial diagnostic reproduction (2026-12-25)

The first diagnostic combined native and Kotlin callback glyph results but
introduced the vendor's explicit nullable RunHandler signature. It was
verified on target, then rejected by Actron's zero-null source policy. It is
historical evidence, not the current fixture or a policy exception.

- The exact fresh helper verified the resolved KLIB fingerprint
  8d0a9eac643536f5d71491d16839429e36222af56a3c61e6d5a14b0510496ba4,
  exported all five bridge symbols and linked the real supplier functions.
  The newly built libkn.so SHA-256 is
  79ffe450a049e6b92178e0c204081a5ead1d320b494af197fd94265fa97f6e4f.
- Signed OpenHarmony HAP SHA-256
  2f7652db8a6b9562be56061f7e2f331cd301bae44545cc3860f5e1456405dea7
  passed signature and exact verification of all five native libraries.
  On isolated OpenHarmony 7.0.0.39 ARM64 with unsigned package denial,
  two real Shape locale taps surrounding Run Actron verified both text
  paths (13 native and 13 callback glyphs each), both real native providers,
  and an actual Idle → Loading → Done → Finished sequence in the same process.
  No native crash or uncaught Kotlin exception occurred in the scoped log.
- The same native build and the separately built Huawei SURFACE HAR were
  packaged using the installed genuine HarmonyOS SDK 6.1.1.125/API 24.
  Unsigned HAP SHA-256
  e501028019b3afc82bfb7d1e0d38dfe2024a07d26f54cb9d017416ac21d07ecd
  passed exact native member verification; manifest target/min 60101024,
  compileSdkType HarmonyOS. No Huawei signing or device execution.
- 27 host tests and ktlint 1.8.0 passed.

## Null-free final witness (2026-12-25)

The second version retains the same five compatibility aliases, packages a
concrete C locale probe and normalizes foreign nullable input at the C
boundary. All 27 host tests, strict nullability source/IR checker self-tests,
compiler regressions, and ktlint 1.8.0 passed locally.

A fresh helper build (53 seconds) verified exact KLIB and supplier
fingerprints and produced libkn.so
dbd95ae3c25412069a2122bb38dcfc0f7637854134d6fd6f8c86a25f01132e10.
Signed OpenHarmony HAP
6f22173ebade5c16cdcf8c9bfaf50425d751affaccde9944f670873686670d30
passed standard test signature and all-five exact member verification.
In an isolated OpenHarmony 7.0.0.39 ARM64 guest with unsigned-HAP denial,
two real Shape locale taps surrounding the real Actron run showed 13
shaped glyphs and successful actual default/known ICU locale conversions.
The same process remained alive and rendered the real
Idle → Loading → Done state. Scoped log SHA-256
5c6896a971015bd02dda406402fabc1af6fc814131d9f0bb8177860016a6e9d3.

The same libkn packaged with the independently built Huawei HAR using
genuine HarmonyOS SDK 6.1.1.125/API24 as unsigned HAP
78fe52209a0ba2f40422a7fcb46bb153ca74215f2c2a34082e5125884b75effc,
with all five native members verified. No Huawei device run.

![Final target screenshot: one Actron run, 13 glyphs and locale OK](skiko-proof.png)
