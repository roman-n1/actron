# Observed native ArkUI smoke (experimental)

The older HarmonyOS page displays the final result of a blocking smoke call.
This separate fixture displays the **actual observed phases** from Actron as
they arrive on the ArkUI thread, like the existing Aurora Compose smoke. It
does not add an OHOS production target, public API, Compose dependency or
published coordinate. The real observed core export is supplied by
[#241](https://github.com/roman-n1/actron/pull/241); it is not present in the
unobserved main fixture. Do not silently substitute the unobserved library.

The C worker calls the bounded Kotlin fixture and forwards the three observed
phases and one terminal result through a capacity-four Node-API thread-safe
function. The worker does not call ArkTS or handle UI objects. Idle, Loading,
Done and successful completion are distinct; a missing/out-of-order phase
or failed Kotlin result does not increment the UI's run counter. Each
successful run requires all three phases. A second start is rejected until
the terminal callback arrives or its environment closes. The page invalidates
its generation on disappearance; an old callback cannot update a replacement
page. It does **not** immediately cancel the Kotlin run on navigation: the
synthetic check owns its bounded lifetime and closes the Store in its own
finally block.

Reference: [Huawei native subthread to UI main-thread communication](https://developer.huawei.com/consumer/en/doc/harmonyos-guides/native_subthread-to-uimain/).

## Linux host contract

With Node.js and matching official Node headers installed:
```sh
NODE_HEADERS=/path/to/include/node bash verification/native-host/ohos/observed/test-host.sh
```

This compiles the same N-API worker with a deliberate C test double and uses
the actual Node runtime. It checks ordered callbacks, repeat runs, duplicate
admission, malformed callback sequences and a failing native result followed
by a successful retry. A separate real Node Worker termination test verifies
that closing the callback environment leaves admission reusable. Set `ACTRON_OBSERVED_LINUX_CORE` to an absolute path
to a real Linux x64 build of the observed fixture to additionally link and
check two real native runs. Neither host mode verifies the ArkTS compiler
nor HarmonyOS. The existing native-host CI also runs both modes after building
the real Linux fixture (this requires #241 to be integrated first). The host-only registration macro is not used
by the OHOS build.

## Actual OHOS target gate

Build the real observed fixture from #241 using the matching OHOS compiler
and coroutines/AtomicFU KLIBs (see the parent native-host README). With the
same DevEco NDK/sysroot, run:

```sh
OHOS_CLANG=/absolute/path/to/clang OHOS_SYSROOT=/absolute/path/to/sysroot \
bash verification/native-host/ohos/observed/build-ohos.sh \
  /absolute/path/to/libactron_smoke.so /absolute/path/to/fresh-output
```

The script verifies ARM64, OHOS dependencies and the observed function export before linking
the N-API adapter. Add the two output libraries to a disposable DevEco
project under `entry/libs/arm64-v8a`, register `index.d.ts` as the local
declaration for `libactron_observed_napi.so`, and use
`ObservedSmokePage.ets` as its test page. Build a development HAP and check
its exact native library bytes; install it on a matching HarmonyOS NEXT
emulator/device, not on Linux. Tap **Run Actron** twice: each run must show
the ordered phases and **Actron verified**, with the count reaching two.
Navigate away during an active run and return: the old callback must not
change the current page; a new run may start after the previous bounded
check finishes. Verify the app remains responsive and logs contain no
native crash. None of those DevEco/HAP or actual device checks is inferred
from the Node host contract.

## Reproducible unsigned OpenHarmony HAP

The separate template uses the Stage application model, OpenHarmony API
26.0.0 and ARM64 only. Tested with SDK components **26.0.0.38 Beta** and
Huawei's Hvigor and hvigor-ohos-plugin **6.26.20**, installed separately in a
disposable development environment. The SDK manager expects a real
`26.0.0/` directory beneath `OHOS_BASE_SDK_HOME` with all five components
(native, ets, js, toolchains and previewer). It will not discover a symlink
at the API directory level; the individual component directories can be
symlinks. No download or global setup is performed by this script.

Use the actual core and bridge from the previous step, plus the same Kotlin
compiler distribution's AArch64 `libc++_shared.so` runtime (not a Linux
library or arbitrary SDK runtime). With matching Node, JDK and installed
Hvigor packages:

```sh
OHOS_BASE_SDK_HOME=/absolute/path/to/sdk-root \
HVIGOR_NODE_MODULES=/absolute/path/to/node_modules \
bash verification/native-host/ohos/observed/build-hap.sh \
  /absolute/path/to/actual-observed-libraries \
  /absolute/path/to/compiler/lib/aarch64-linux-ohos/libc++_shared.so \
  /absolute/path/to/fresh-project
```

This stages a disposable project without altering the input libraries,
compiles the actual ArkTS page, builds an **unsigned** debug HAP, and checks
its three native library entries byte-for-byte, its OpenHarmony module
metadata and compiled observation bytecode markers. A failed build keeps
its project for diagnosis. The script does not sign, install or start
anything. The unsigned HAP is not a consumer release or evidence of
HarmonyOS NEXT runtime compatibility. The device gate above remains
required. Run the lightweight verifier controls with

```sh
python3 -B -m unittest discover -s verification/native-host/ohos/observed -p test_verify_hap.py
```

## Real isolated Oniro ARM64 runtime verification

The observed host fixture runs on a dedicated native worker, so its Store uses
the worker's `runBlocking` event-loop dispatcher explicitly. The ordinary
unobserved C smoke still uses `Dispatchers.Default`. The original observed
fixture aborted at coroutine dispatch during startup on Oniro/OpenHarmony
7.0.0.39; this fixture-level execution-context change preserves its state,
event, cancellation and close assertions. A Store exception is reported and
fails the run instead of terminating the application or falsely succeeding.
This does not establish that the vendor's default dispatcher is fixed.

With a disposable **Oniro v7.0.7 ARM64** local emulator (OpenHarmony 7.0.0.39,
API 26), the public emulator's documented test image default accepts unsigned
debug HAPs. Do not change signature policy or developer/security settings.
Once it has booted and its screen is normally unlocked, the following verifies
the actual compiled screen twice using the HDC UI tree and real button taps:

```sh
python3 verification/native-host/ohos/observed/verify-oniro-hap.py \
  --hdc /absolute/path/to/hdc \
  --hap /absolute/path/to/entry-default-unsigned.hap \
  --hap-sha256 <exact-hap-sha256> \
  --target 127.0.0.1:55555 --disposable-oniro \
  --evidence /absolute/path/to/fresh-evidence
```

This installs only the explicit HAP on the caller's confirmed disposable guest,
checks its OS version and architecture, and requires a fresh Ready / Runs: 0
followed by two actual clicks with ordered phases and counters 1 and 2. It
does not provision an emulator or unlock a protected device. It does not
establish commercial Huawei HarmonyOS runtime compatibility.
