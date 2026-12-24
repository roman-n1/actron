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
official Linux KLIBs and OHOS KLIBs.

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
fixture. The normal Gradle build, platform matrix and published coordinates
are unchanged.

For an independent Linux ARM64 run, use the matching cross-compiler and
QEMU user-mode runner. This exercises the ARM library against a Linux sysroot,
not the Aurora operating system:

```sh
out=build/native-host/linux_arm64
"$ARM64_CC" -std=c17 -Wall -Wextra -Werror verification/native-host/host.c \
  -L"$out" '-Wl,-rpath,$ORIGIN' -lactron_smoke -o "$out/native-host"
"$QEMU_AARCH64" -L "$ARM64_SYSROOT" "$out/native-host"
```

## Actual platform verification

**Aurora.** Link a Qt/QML host with the
[Aurora SDK](https://developer.auroraos.ru/doc/software_development/first_experience),
package an RPM, and verify an action and live state update on an Aurora guest
or device. [Aurora Multiplatform](https://omprussia.gitlab.io/kmp/docs/book/main.html)
provides a separate alpha Compose toolchain. It is not required for this check.

**HarmonyOS NEXT.** A linked library is not a verified HAP. The N-API smoke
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
`readelf`; set `--readelf` to override the executable):

```sh
python3 verification/native-host/ohos/stage_deveco.py \
  --native-dir build/native-host/ohos_arm64 \
  --output build/native-host/ohos-deveco-overlay
```

Use a fresh output directory with one writer. The script checks both ELF files,
their architecture, library dependencies, and the smoke symbol; it copies the
checked files, the smoke page, and the package's ArkTS declaration into a
separate directory. It does not edit an existing DevEco project, compile
ArkTS, build a HAP, or verify target execution.

Use a disposable native DevEco project for ARM64 and copy the overlay's
`entry/` contents into it. Add the dependency below to the `dependencies`
object in the DevEco module's `entry/oh-package.json5` (do not replace other
entries), and register `pages/SmokePage` as a page in the module's page profile. Set
`EntryAbility.onWindowStageCreate` to load `pages/SmokePage` rather than the
template's original page, and select the phone device type for this ARM64 fixture.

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

This checks that the two native files under `libs/arm64-v8a` match the
staged, previously checked libraries byte for byte. It rejects a package with
duplicate verified members or copies of the smoke libraries under a different ABI.
Keep these two prebuilt libraries unmodified in your packaging setup: if the
SDK strips or replaces them, the exact-byte check will not pass. In the
disposable module's `entry/build-profile.json5`, keep native stripping enabled
and exclude only the two verified fixture libraries:

```json5
"buildOption": {
  "nativeLib": {
    "debugSymbol": {
      "strip": true,
      "exclude": ["**/libactron_smoke.so", "**/libactron_smoke_napi.so"]
    }
  }
}
```

This was verified with DevEco Studio 6.1.1 Release (SDK 6.1.1.125/API 24)
on macOS ARM64, using the CPF toolchain's own pinned OHOS sysroot
`sysroot-ohos-26.0.0.38-01` for the Kotlin library and N-API bridge. The
unsigned ARM64 HAP assembled successfully; its manifest and both native
library hashes passed `verify_hap.py`. The unmodified default strip step
changed the library bytes and correctly failed verification. This records
packaging evidence only: signing and execution on a HarmonyOS NEXT device
or emulator remain unverified.

The JSON output records the HAP and native hashes, the bundle/module/ability,
and all three API fields from the actual manifest. It does **not** check the
signature or launch the app.

On a development-enabled HarmonyOS NEXT ARM64 device or emulator, use the SDK's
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

Run the overlay helper's host tests on Linux x86-64 with `cc`, `readelf`, and
Python 3:

```sh
python3 -m unittest discover -s verification/native-host/ohos -p 'test_*.py'
```

The separate
[CPF Compose example](https://gitcode.com/CPF-KMP-CMP/kmp-cmp-example/tree/cmp-example)
does not establish compatibility of Actron's existing Compose adapters.
