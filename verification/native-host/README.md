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

The verification-only C entry point `actron_native_smoke_observe` accepts a
nullable `void (*observe)(int32_t phase)` callback. Its non-null callback receives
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

In a [native DevEco project](https://developer.huawei.com/consumer/en/doc/harmonyos-guides/ide-project-structure),
bundle both libraries under `entry/libs/arm64-v8a`, register `ohos/index.d.ts`
as the local declaration for `libactron_smoke_napi.so`, and use
`ohos/SmokePage.ets` as the test page. Expected on the device: tapping the
button changes the status to `Actron smoke passed`. The ArkTS page, signing
and HAP still require a DevEco run. The separate
[CPF Compose example](https://gitcode.com/CPF-KMP-CMP/kmp-cmp-example/tree/cmp-example)
does not establish compatibility of Actron's existing Compose adapters.
