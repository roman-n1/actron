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
