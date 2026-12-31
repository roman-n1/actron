# Kotlin Multiplatform target matrix

Use the unsuffixed Maven coordinates in `commonMain`; Gradle resolves the publication
for your target. The matrix describes this repository, not necessarily an older Maven
Central release.

| Modules | Targets |
| --- | --- |
| Statechart (including Store runtime, journals, logging and causal tracing), persistence, test, timetravel | Android JVM, JVM, JS, Wasm JS, Wasm WASI; all Native targets listed below |
| Decompose (including sessions) | Android JVM, JVM, JS, Wasm JS; all three iOS targets, macOS Arm64, Linux x64 and Arm64, both tvOS targets, watchOS Arm64 and Simulator Arm64 |
| Compose (including pending effects) and timetravel-compose | Android JVM, JVM desktop, browser JS/Wasm JS, iOS Arm64 and Simulator Arm64, macOS Native Arm64 (experimental in Compose) |
| Diagnostics SDK adapter | Android JVM, JVM |
| Diagnostics Crashlytics adapter | Android JVM |

Native targets for headless modules:

- iOS: `iosArm64`, `iosSimulatorArm64`, `iosX64`.
- macOS: `macosArm64`; Linux: `linuxX64`, `linuxArm64`; Windows: `mingwX64`.
- tvOS: `tvosArm64`, `tvosSimulatorArm64`.
- watchOS: `watchosArm64`, `watchosDeviceArm64`, `watchosSimulatorArm64`.

Actron does not add [deprecated Kotlin/Native targets](https://kotlinlang.org/docs/native-target-support.html).
Android JVM is separate from deprecated Android Native targets. JVM desktop and macOS
Native are also separate. `wasmWasi` runs without a browser; it is not `wasmJs`.
Decompose 3.7.0 publishes both Linux variants. It does not publish Windows Native,
watchOS Device Arm64, or WASI variants. Compose and SDK adapters use their own upstream platform coverage; they are
not required to use the machine runtime. The optional StateChart logger writes to
standard output on every target.

## Journal storage

`FileSegmentStorage` uses the host filesystem on Android JVM, JVM and Native.
On JS and Wasm use `InMemorySegmentStorage` or supply a `SegmentStorage` for the
host, for example a WASI storage configured for its preopened directories. This does
not change the journal format or promise persistence through a power cut.

## Verification

CI publishes each new variant to an isolated Maven repository, verifies its
coordinates and payload, and compiles a separate consumer with no project dependency
on Actron. It also runs the consumer on macOS Arm64, Linux x64 (including retained Decompose machines), Windows
x64, and the Node.js WASI host. Linux Arm64, iOS, tvOS and watchOS consumer
variants are compile-checked, not run on devices. All eight Apple consumer profiles
run on one macOS runner, each with an isolated repository and its own result and timing.
The iOS Arm64 Simulator runtime tests, Apple API/device compilation, and iOS resource
soak remain separate, for four macOS jobs per PR. The release workflow checks the
same consumer profiles before uploading the unsigned Maven repository.

The WASI checks use Node.js, not the browser or Wasm JS. During verification the
same WASI test binary passed consistently on Node.js but intermittently trapped
on Wasmtime 46.0.1. The target remains Wasm WASI; this is a test host choice.

## Experimental operating system evidence

These observations are from checkout experiments, not separately published Maven
artifacts for these operating systems. Core execution, graphical execution, package
construction and a full operating-system guest are different claims.

| OS / experiment | Actual evidence | Not established |
| --- | --- | --- |
| Aurora 5.2.1.200 ARM64 | [Compose + Actron signed RPM on ARM64 emulator](../../verification/compose-ports/aurora/actron/README.md) ([#245](https://github.com/roman-n1/actron/pull/245)) | Physical device, official target publication |
| Aurora 5.2.1.200 x64 | Native core cycles in an isolated vendor guest; signed Qt/Silica RPM built ([#208](https://github.com/roman-n1/actron/pull/208), experimental PR) | Actual graphical app launch |
| OpenHarmony 7.0 ARM64 | Tencent Compose text/UI [witness](../../verification/compose-ports/harmony/skiko-compatibility.md) ([#284](https://github.com/roman-n1/actron/pull/284)); native ArkUI ([#273](https://github.com/roman-n1/actron/pull/273)) | Huawei NEXT device execution |
| Huawei HarmonyOS NEXT | HAP built with Huawei SDK, ARM64 payload checked ([#255](https://github.com/roman-n1/actron/pull/255)) | Actual running Huawei device or emulator |
| KasperskyOS CE ARM64 | Actual machine through Kotlin/JS + QuickJS/C bridge in QEMU ([#321](https://github.com/roman-n1/actron/pull/321)); Raspberry Pi UI KPA built ([#276](https://github.com/roman-n1/actron/pull/276)) | Kotlin/Native ABI, physical Pi UI |
| ALT p11 / openEuler 24.03 x64 | Actual native core in guest distributions ([#277](https://github.com/roman-n1/actron/pull/277)) | Desktop UI |
| Astra Linux SE 1.8.7 x64 | Actual native core in official UBI userspace (receipt below) | Separate Astra kernel, desktop/FLY and Inspector UI |
| RED OS / ROSA Linux | No successful runtime receipt | Core and UI compatibility |

### Astra Linux SE 1.8.7 userspace receipt (2026-12-31)

The official [Astra UBI registry](https://registry.astralinux.ru/descriptions/local/containers/)
amd64/Linux image was verified against the SHA-256 manifest, config and layer digests:
`786169c9a41bfd3de0f5096f7c9e392abc0514284f780f15f6d2192658fa917a`,
`103af48ead4001b5b14e17ab7bbc86ff94eda40f701f7856c1e5c27dda75c120`,
`8f044b6f9cb4bb0962a07a35963349788ba44199aac0091ff54502020d924a00`
(layer 44,291,421 bytes).
A clean [Actron revision](https://github.com/roman-n1/actron/tree/ee413729cf08f86602430d5f00fcbb3741524488)
was built with the existing [Native host recipe](../../verification/native-host/README.md)
on Linux x64. The x86-64 ELF C host SHA-256 was
`7a0d442fbe77b56ef146eb0a76c919be26e06cb2f8fed86a9a050d587c613c27`
and Kotlin/Native shared library
`cdd1698c226cb22fe10ad99e3855c0ed9e0c1334cf8b2f436a822c7877d305fb`.

The verified layer was extracted into an isolated rootfs and run using unprivileged user,
mount, PID and network namespaces and chroot, without binding host libraries or granting
network access. `/etc/os-release` identified `astra`, `VARIANT_ID=se`;
`/etc/astra_version` reported `1.8.7` and `getconf GNU_LIBC_VERSION` reported
`glibc 2.36`. The loader resolved the copied library with an explicit local
`LD_LIBRARY_PATH=/actron-witness` because the chroot omitted procfs and the initial
`$ORIGIN` lookup failed. It resolved the other shared libraries inside the rootfs.
The host kernel was Linux 6.18.64, shared with the container. The actual executable
reported three Idle → Loading → Done cycles and three Finished events, then:

```text
Actron native host: observed Idle, Loading and Done in two separate runs
Actron native host: state, event, cancellation and close OK
ASTRA_USERSPACE_EXIT=0
```

This is a successful core/userspace portability witness, not a desktop test, a
separate hardened kernel boot or a promise of official Astra certification.
