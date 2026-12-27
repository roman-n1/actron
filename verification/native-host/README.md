# Native host verification (experimental)

The check compiles the real `actron-statechart` sources and calls an exported
function from C. The Kotlin fixture dispatches actions, observes transitions
and an event, and verifies that work owned by the loading state is cancelled
on exit. It needs no Compose, graphical session, or network in the running
host. The exported blocking smoke function is not a production bridge.

| Target | Compiler | Coroutines | AtomicFU |
| --- | --- | --- | --- |
| `linux_x64`, `linux_arm64` | Kotlin/Native 2.4.21 | 1.11.0 | 0.32.1 |
| `ohos_arm64` | CPF Kotlin/Native 2.4.20-0.1.0-07 | 1.11.0-0.1.0-07 | 0.33.0-0.1.0-07 |

Use the target's KLIB artifacts from Maven Central (Linux) or the
[CPF Kotlin port's Maven repository](https://gitcode.com/CPF-KMP-CMP/kotlin)
(OHOS). Use a separate Kotlin/Native cache for each compiler. Do not mix
official Linux KLIBs and OHOS KLIBs. The OHOS native variants publish two
files each: the main KLIB and its `-cinterop-interop.klib` classifier. Use the
matching files and digests from the published Gradle module metadata. The OHOS
command requires both interop libraries and treats partial-linkage diagnostics
as errors; otherwise a successful link can conceal a fatal `IrLinkageError`.

From the repository root, once the matching compiler and dependencies are
installed:

```sh
KONANC=/absolute/path/bin/konanc \
COROUTINES_KLIB=/absolute/path/coroutines.klib \
ATOMICFU_KLIB=/absolute/path/atomicfu.klib \
bash verification/native-host/compile.sh linux_x64
```

The same command takes `linux_arm64` or `ohos_arm64`. It compiles the core and
links a smoke shared library under `build/native-host/<target>`. On Linux x86-64
it builds and runs the C host for `linux_x64`; cross-linking does not run the
fixture. For OHOS also supply the two cinterop libraries explicitly:

```sh
KONANC=/absolute/path/bin/konanc \
COROUTINES_KLIB=/absolute/path/coroutines.klib \
ATOMICFU_KLIB=/absolute/path/atomicfu.klib \
COROUTINES_INTEROP_KLIB=/absolute/path/coroutines-cinterop-interop.klib \
ATOMICFU_INTEROP_KLIB=/absolute/path/atomicfu-cinterop-interop.klib \
bash verification/native-host/compile.sh ohos_arm64
```

The normal Gradle build, platform matrix and published coordinates are unchanged.

For an independent Linux ARM64 run, use the matching cross-compiler and
QEMU user-mode runner. This exercises the ARM library against a Linux sysroot,
not the Aurora operating system:

```sh
out=build/native-host/linux_arm64
"$ARM64_CC" -std=c17 -Wall -Wextra -Werror verification/native-host/host.c \
  -L"$out" '-Wl,-rpath,$ORIGIN' -lactron_smoke -o "$out/native-host"
"$QEMU_AARCH64" -L "$ARM64_SYSROOT" "$out/native-host"
```

The verification-only C entry point `actron_native_smoke_observe` requires a
non-null `void (*observe)(int32_t phase)` callback. It receives
`0` (Idle), `1` (Loading), and `2` (Done) from observed Actron state, not from
the UI. The callback is not retained after the blocking call returns. A host
should invoke this on a worker and marshal UI updates back to the UI thread.
Use the return code for the entire check: reaching Done does not by itself
verify the event, cancellation and shutdown. The original C smoke entry point
is unchanged. This is not a production ABI.

## Actual platform verification

**Aurora.** Link a Qt/QML host with the
[Aurora SDK](https://developer.auroraos.ru/doc/software_development/first_experience),
package an RPM, and verify an action and live state update on an Aurora guest
or device. [Aurora Multiplatform](https://omprussia.gitlab.io/kmp/docs/book/main.html)
provides a separate alpha Compose toolchain. It is not required for this check.

**HarmonyOS NEXT and OpenHarmony.** A linked library is not a verified HAP. The N-API smoke
bridge in `ohos/bridge.c` uses an asynchronous worker so the blocking smoke
function never runs on ArkUI's thread. Build it after the OHOS Kotlin library
with the same SDK and sysroot:

```sh
out=build/native-host/ohos_arm64
"$OHOS_CLANG" --target=aarch64-linux-ohos --sysroot="$OHOS_SYSROOT" \
  -std=c17 -Wall -Wextra -Werror -fPIC -shared -Wl,--no-undefined \
  verification/native-host/ohos/bridge.c -L"$out" \
  -lactron_smoke -l:libace_napi.z.so -o "$out/libactron_smoke_napi.so"
```

Once both libraries are built, stage an isolated overlay (Python 3 and GNU
`readelf`; set `--readelf` to override the executable). Set `OHOS_CXX_RUNTIME`
to the ARM64 `libc++_shared.so` from the exact CPF compiler's native LLVM
installation (`lib/aarch64-linux-ohos/libc++_shared.so`); do not substitute a
Linux or Android library. The OpenHarmony app namespace cannot load this
runtime unless it is packaged.

```sh
python3 verification/native-host/ohos/stage_deveco.py \
  --native-dir build/native-host/ohos_arm64 \
  --cxx-runtime "$OHOS_CXX_RUNTIME" \
  --output build/native-host/ohos-deveco-overlay
```

Use a fresh output directory with one writer. The script checks all three ELF files,
their architecture, library dependencies, and the smoke symbol; it copies the
checked files, the smoke page, and the package's ArkTS declaration into a
separate directory. It does not edit an existing DevEco project, compile
ArkTS, build a HAP, or verify target execution.

Use a disposable native DevEco project for ARM64 and copy the overlay's
`entry/` contents into it. Add the dependency below to the `dependencies`
object in the DevEco module's `entry/oh-package.json5` (do not replace other
entries), and register `pages/SmokePage` as a page in the module's page profile. Set
`EntryAbility.onWindowStageCreate` to load `pages/SmokePage` rather than the
template's original page. Use `runtimeOS: "HarmonyOS"` and the phone device
type for HarmonyOS NEXT, or a separate `runtimeOS: "OpenHarmony"` project with
numeric API versions and `deviceTypes: ["default"]` for the Oniro guest. Do
not treat a package built for one runtime as verified on the other.

```json
"libactron_smoke_napi.so": "file:./src/main/cpp/types/libactron_smoke_napi"
```

See Huawei's [third-party .so integration guide](https://developer.huawei.com/consumer/en/doc/HarmonyOS-Guides/integrate-third-party-dlls/)
and [command line build guide](https://developer.huawei.com/consumer/en/doc/harmonyos-guides/ide-command-line-building-app/).
After building a HAP in your local DevEco project, check the actual package.
An unsigned package can be verified, but a **development-signed** HAP is needed
for installation. Verify the signed package again before installing it:

```sh
python3 verification/native-host/ohos/verify_hap.py \
  --hap "$HAP" --overlay build/native-host/ohos-deveco-overlay
```

This checks that all three native files under `libs/arm64-v8a` match the
staged, previously checked libraries byte for byte. It rejects a package with
duplicate verified members or copies of the smoke libraries under a different ABI.
Keep these three prebuilt libraries unmodified in your packaging setup: if the
SDK strips or replaces them, the exact-byte check will not pass. In the
disposable module's `entry/build-profile.json5`, keep native stripping enabled
and exclude only the three verified fixture libraries:

```json5
"buildOption": {
  "nativeLib": {
    "debugSymbol": {
      "strip": true,
      "exclude": ["**/libactron_smoke.so", "**/libactron_smoke_napi.so", "**/libc++_shared.so"]
    }
  }
}
```

An initial unsigned HarmonyOS NEXT HAP was assembled with DevEco Studio 6.1.1
Release (SDK 6.1.1.125/API 24) on macOS ARM64. Its two original smoke binaries
matched the staged files, but OpenHarmony runtime testing exposed missing C++
and cinterop dependencies in that original fixture. It is not a runtime-valid
package receipt; build a fresh package with the corrected inputs above.
HarmonyOS NEXT device or emulator execution remains unverified.

The JSON output records the HAP and native hashes, the bundle/module/ability,
the SDK type, and all three API fields from the actual manifest. It does **not** check the
signature or launch the app. Use the SDK signing tool to verify the signature
separately. For an isolated Oniro test guest, require the standard signed-app
policy `deny`, not the image's default allowance of unsigned HAPs.

On a development-enabled ARM64 device or emulator, use the SDK's
[HDC](https://developer.huawei.com/consumer/en/doc/HarmonyOS-Guides/hdc/) and
[Ability Assistant](https://developer.huawei.com/consumer/en/doc/HarmonyOS-Guides/aa-tool/).
With `TARGET` from `hdc list targets`, `BUNDLE` from `bundleName` and
`ABILITY` from `mainElement` in the verification output:

```sh
hdc -t "$TARGET" install "$HAP"
hdc -t "$TARGET" shell aa start -b "$BUNDLE" -a "$ABILITY"
```

Open the smoke page, record `Successful runs: 0`, then press **Run Actron
smoke** twice, waiting for each run to finish. A fresh run must show
`Actron smoke passed` and counts `1` then `2`. Preserve the HAP verification
output and the observed OS version/API and counts. Keep the NDK used to build
the native libraries separate from both the manifest APIs and the tested
device OS. Do not publish the target's connection identifier. Neither the
overlay nor its host checks substitute for this run.

## OpenHarmony runtime receipt (2026-12-24)

The isolated [Eclipse Oniro 7.0.6 ARM64 emulator](https://github.com/eclipse-oniro4openharmony/device_board_oniro/releases/tag/v7.0.6)
booted on Apple Silicon using QEMU 11.2.0/HVF. The actual guest reported
`OpenHarmony-7.0.0.39`, API 26, and `aarch64`. A separate signed OpenHarmony
HAP (DevEco SDK 6.1.1.125/API 24) passed package hash verification and
`hap-sign-tool verify-app`, and installed with the guest's unverified-HAP
policy set to `deny`. The initial UI showed `Successful runs: 0`. Two real
button taps incremented it to `1` and `2`, each with `Actron smoke passed`.
Both executions logged
`Idle -> Loading`, `Loading -> Done`, and `observed Finished`; the unchanged
fixture also awaits entry-job cancellation and store closure.

The native libraries used the CPF compiler's pinned `sysroot-ohos-26.0.0.38-01`;
the NDK version remains distinct from the package manifest API and the guest API.

The first package opened but could not load `libc++_shared.so`. Bundling the
matching compiler runtime exposed a second failure, `IrLinkageError` on
`coroutines_atomic_store_release`. Including the two published cinterop
KLIBs resolved that failure. Both corrective inputs are now mandatory for
this OHOS fixture, not optional runtime workarounds.

| Verified input or output | SHA-256 |
| --- | --- |
| Oniro ARM64 release ZIP | `23be627fdb228ecffc859aa78baf43342acb1fd933914be0f4865eb1307d3072` |
| Coroutines cinterop KLIB | `7ac59b262728f1d84c3a245ca3f8c7ca76ebb935257095cd2f4a813cd073d29b` |
| AtomicFU cinterop KLIB | `9013a7a3a24039092fe5a6b16bbc89cd846297ba4fe22965003fc198256f409c` |
| Actron core | `41540601af881a147f5bd492d7ab88c700cbeb64981d9cff14fcc5cc686372c6` |
| N-API bridge | `781cb0dcbd7f87d6bd749e2eca7a357525c8bc716b998b09d78ff24773ea38ac` |
| C++ runtime | `c1ac8e9623ebd501d73b785264a586e21ce9f83bdbfe7afd35f8d5045caa84cd` |
| Signed OpenHarmony HAP | `20fcbf54e93d27ad95b1ca40fca2be4f29ccf412d366723e6ca95477b37467ab` |

This establishes the ArkUI/native Actron fixture on OpenHarmony ARM64, not
Huawei HarmonyOS NEXT or a Compose port. The test HAP and the library binary
are not published platform coordinates.

Run the overlay helper's host tests on Linux x86-64 with `cc`, `readelf`, and
Python 3:

```sh
python3 -m unittest discover -s verification/native-host/ohos -p 'test_*.py'
```

The separate
[CPF Compose example](https://gitcode.com/CPF-KMP-CMP/kmp-cmp-example/tree/cmp-example)
does not establish compatibility of Actron's existing Compose adapters.
