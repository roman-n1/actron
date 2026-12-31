# Inspector and agent tooling: physical release isolation

A hidden button or runtime boolean is not a security boundary. A normal release
must not contain the developer listener, MCP server, writable registry, remote
command adapter, recording Inspector, time-travel experiment controls, or their
transitive tooling artifacts. The owner-facing developer integration is debug-only
and opt-in. An application must not accept network actions merely because its
Store can dispatch local typed actions.

## What the library still provides

`MachineStore.state`, local typed input dispatch, persistence and documented
application-owned observation callbacks are part of ordinary operation. Removing
them would remove the library's application functionality. They create **no**
remote listener or agent capability. OpenTelemetry/Sentry and Crashlytics bridges
are independent optional telemetry adapters, not Inspector transports; the base
production modules must not transitively pull them in. An app that deliberately
chooses an external telemetry SDK must audit its data, permissions and consent
separately. Do not equate application-owned local APIs with debug remote access.

## Enforced checks

1. `checkDebugGraph` verifies the project dependency direction. The real published
   Maven verifier checks POM and Gradle metadata variants, payload hashes, the
   exact production/tooling transitive graph, and absence of optional vendor
   telemetry adapters from the base production modules. The existing external
   consumer compiles the published artifact, not source substitution. Its strict
   JVM/Android release profile resolves the actual runtime classpath without
   developer tools or optional telemetry; the separately opted-in adapter profile
   is still checked.
2. The Maven verifier additionally inspects **actual binary contents**: JVM class
   identity and symbolic class/descriptor references, AAR `classes.jar` and nested
   JARs, and common/KLIB class declarations, qualified type references and IR markers.
   It compares actual tooling-owned class identities from the same publication, including types
   sharing the `actron.timetravel` package with legitimate checkpoint persistence.
   Production debug namespaces, direct socket/listener types and MCP/server
   dependency references fail the check. This gate is used by existing Maven
   consumer checks and the final pre-upload task. `verifyAndReleaseMavenCentral`
   checks the exact per-project Central staging files, not a separately rebuilt
   repository. The pinned Vanniktech 0.37.0 plugin uploads at successful end of
   build; a failed staging verification fails that build. Recheck this lifecycle
   when updating the publishing plugin. This is not a proof against arbitrary
   obfuscation or malicious build changes after verification.
3. In the Android application module (`:app` or `:androidApp`), use `debugImplementation`
   **and** place the integration in debug sources and manifest. The single-variant Android-KMP
   library plugin does not offer a debug/release split; do not move tooling into its `androidMain`. Verify the actual
   release runtime classpath and final release DEX/manifest, with a positive debug
   control. The [independent Android witness](../../tooling/actron-mcp/README.md#independent-android-consumer-witness-disposable-emulator-only)
   demonstrates this on a real ordinary application with the same three application-owned Stores (two switch instances and a distinct command machine).
   The deliberate release-source leak mutant compiles, but its final DEX is
   rejected. Do not substitute a release flag, a source grep or an R8 name check
   alone for the actual dependency/artifact check. If shipping a Play AAB, inspect all feature
   modules in that bundle or the complete split APK set; a universal APK can exclude
   non-fused features ([bundletool](https://developer.android.com/tools/bundletool#generate_apks)).

The release check is applied to Actron's publication artifacts and controlled
consumer witnesses. A downstream developer intentionally adding a debugger to
`implementation`, writing their own listener or directly enabling telemetry can
change their own release. Verify their actual resolved dependencies and final
package; Actron cannot guarantee the contents of arbitrary application code.
Use the [installation examples with BOM and release/debug/test scopes](../../README.md#installation),
[application-owned practices](../../actron-timetravel/README.md) and [capability map](capabilities.md)
to choose debug-only integrations.

## Checkout-only controlled agent action boundary

The [protected action fixture](../../verification/inspector-action-transport-fixture/README.md)
is an isolated, unpublished JVM build that composes exact pinned ordinary source with five
explicit debug-only runtime overlays and selected P0 source copies. It is not included in
root Gradle settings, Maven metadata or the BOM. Its local runtime **replaces**, never stacks
on top of, an ordinary runtime in the disposable debug host; the normal artifact is built and
loaded independently. Never copy these overlays or their generated output into ordinary
`commonMain`, an Android-KMP library's `androidMain`, a release application or Maven staging.
The fixture is not a new debug Maven dependency.

The normal release classes and source archive are verified against static pristine seam
identities; real same-name class substitutions and real protected transport classes,
including disguised archive paths, are rejected. The independent ordinary consumer confirms
its actual runtime code source, excludes developer classes and rejects a duplicate runtime
before dispatch. The existing release publication gate is unchanged and remains mandatory
on the exact stable candidate. These JVM controls do not establish device runtime or arbitrary
downstream app isolation.

A read grant is never a write grant. The v4 local fixture requires a separate owner decision
for a specific typed action generation and instance. Revocation before reservation means no
admission; after reservation an actual commit may occur, with the receipt kept owner-only.
A neutral denial or `unknown_delivery` is not an admission rejection or safe retry.
The owner closes/revokes the action session before registry/Store teardown. A separately
retired capture is recognized on the next bounded read poll, not instantly without polling.
No runtime flag or R8-only hiding is a security boundary.

## Verification evidence (unsigned local beta.4 staging, not an uploaded release)

The complete unsigned local Maven staging for `1.0.0-beta.4` built on the Mac and passed 16 consumer
profiles (141 production binary payload inspections, with common artifacts
repeated between profiles): JVM, Android, JS, Wasm, iOS ARM64/simulator and x64,
macOS ARM64, Linux x64/ARM64, Windows Native, tvOS and watchOS variants, and WASI.
These are artifact/metadata checks, not runtime launches on all platforms.
The real external Maven consumer without optional telemetry compiled Android
and ran its JVM tests, and its resolved production runtime graph had only
`actron-compose`, `actron-statechart`, `actron-decompose` and `actron-persistence`.
The separately opted-in JVM and Android telemetry profiles also compiled.
The independent Android app was then built against this local Maven staging with
versionless dependencies aligned by the published BOM. The resolved release graph
contained only BOM and statechart; the debug graph separately selected time travel
and its Compose integration. Both APKs built and the final DEX/manifest gate
confirmed debug tooling in debug and its absence from release. The earlier
two-Store real emulator/UI witness was a separate runtime check. The current
generic three-Store app and exact external beta.4 APKs then passed the full
official MCP SDK witness on an isolated official API 36 AOSP ARM64 emulator:
wrong identities, owner consent/denial, real command, gap, revocation, fresh
consent and background cut; the ordinary release UI worked without a developer
activity or listener. This does not claim a physical device or generic iOS/browser
runtime. The existing Android Maven-consumer check now builds and inspects
both APKs from its same fresh local staging. The actual stable 1.0.0 candidate
must repeat these staging, artifact and consumer checks before any upload.

Four negative Maven copies contained actual tooling payloads while retaining
matching payload size and recalculated metadata hashes: a JVM `HistoryTimeline`
class, an Android nested JAR containing it, an Inspector KLIB metadata fragment,
and a shared `actron.timetravel` KLIB declaration of `HistoryTimeline` hidden
in the production persistence artifact. Each was rejected by the binary gate,
not by a stale hash or broken dependency graph. Eight unit tests and five
named source mutants exercise the scanner itself; do not report this as a
whole-library PIT score. No Maven Central upload was attempted.

The final publication gate was also exercised on ten isolated repository copies
containing the actual 109 local Maven coordinates, with all 16 profiles passing.
A real debug class inserted into the JVM core and accompanied by recalculated
metadata and sidecar hashes was rejected by the staging gate. Seven inventory
checks and four targeted staging-checker mutations passed/detected respectively.
The Gradle release entry point was verified with `--dry-run`: all 109 Central
publication tasks precede the final check. No signed Central upload or live
Portal deployment was performed by this local verification.
