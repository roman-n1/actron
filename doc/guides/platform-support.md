# Kotlin Multiplatform target matrix

Use the unsuffixed Maven coordinates in `commonMain`; Gradle resolves the publication
for your target. The matrix describes this repository, not necessarily an older Maven
Central release.

| Modules | Targets |
| --- | --- |
| Core, statechart, message, observability, logging, persistence, diagnostics, test, statechart-test, timetravel, timetravel-test | Android JVM, JVM, JS, Wasm JS, Wasm WASI; all Native targets listed below |
| Decompose and Decompose session | Android JVM, JVM, JS, Wasm JS; all three iOS targets, macOS Arm64, both tvOS targets, watchOS Arm64 and Simulator Arm64 |
| Compose, statechart-compose and timetravel-compose | Android JVM, JVM desktop, browser JS/Wasm JS, iOS Arm64 and Simulator Arm64, macOS Native Arm64 (experimental in Compose) |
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
Decompose 3.5 does not publish Linux, Windows Native, watchOS Device Arm64, or WASI
variants. Compose and SDK adapters use their own upstream platform coverage; they are
not required to use the machine runtime. On WASI the default logger writes to stdout rather than Kermit.

## Journal storage

`FileSegmentStorage` uses the host filesystem on Android JVM, JVM and Native.
On JS and Wasm use `InMemorySegmentStorage` or supply a `SegmentStorage` for the
host, for example a WASI storage configured for its preopened directories. This does
not change the journal format or promise persistence through a power cut.

## Verification

CI publishes each new variant to an isolated Maven repository, verifies its
coordinates and payload, and compiles a separate consumer with no project dependency
on Actron. It also runs the consumer on macOS Arm64, Linux x64, Windows
x64, and the Node.js WASI host. Linux Arm64, iOS x64, tvOS, and watchOS variants
are compile-checked, not run on devices. iOS x64, tvOS and watchOS consumer checks
share one macOS runner but verify each publication separately. iOS Arm64 Simulator
keeps its existing test job. The release workflow checks the same artifacts before
uploading the unsigned Maven repository.

The WASI checks use Node.js, not the browser or Wasm JS. During verification the
same WASI test binary passed consistently on Node.js but intermittently trapped
on Wasmtime 46.0.1. The target remains Wasm WASI; this is a test host choice.
