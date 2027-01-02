# API stability and compatibility (1.x)

This policy applies from the first stable Actron release, 1.0.0. Until it is
published, checkout builds and beta.4 are not the stable API baseline.
Published artifacts are immutable. Use one released Actron version across the
modules, preferably through the [BOM](../../README.md#installation).

## Supported surfaces

| Surface | Compatibility boundary |
| --- | --- |
| Application APIs in `actron-statechart` (including Store, StateChart, logging and observability), `actron-compose`, `actron-decompose` and `actron-persistence` | Documented public Kotlin APIs on their published targets. |
| Published test and developer APIs in `actron-test`, `actron-timetravel` and `actron-timetravel-compose` | The documented public API is also supported; use these modules only in test/developer configurations, not ordinary release applications. |
| Optional `actron-diagnostics-sdk` and `actron-diagnostics-crashlytics` | Documented adapter APIs on their published targets; the external SDK and its configuration have separate compatibility and privacy requirements. |
| `actron-bom` | Version alignment only; it does not select dependencies or configure the consumer toolchain. |

The supported API does not include Kotlin `internal` declarations or
`@InternalActronApi` declarations (including `StoreBuilder` and
`createRuntimeStore`), even when their signatures appear in a binary API dump.
A third-party experimental opt-in retains its own meaning. The supported API is
not the same thing as every class in a JAR/KLIB or every function reachable by
reflection.

The checkout-only MCP/CLI, protected agent-action debug runtime fixture,
IDE plugin, flat chart editor, native host bridges and experimental OS witnesses
are not Maven/BOM application APIs. Their documented capabilities and limits
remain explicit, but the 1.x library compatibility policy does not promise a
stable remote protocol, integration ABI or runtime on an unverified target.
The published developer modules above are distinct from these checkout tools.
Published targets marked experimental in the target matrix retain that status;
publication alone does not establish a stable runtime or integration guarantee.
See the [capability map](capabilities.md),
[release isolation boundary](release-boundary.md) and
[target matrix and evidence](platform-support.md).

## Updates within the 1.x line

Keep supported source APIs and binary APIs compatible in patch and minor
releases, with additive changes in minor releases. Treat a change that
breaks supported application source, binary linkage or documented behavior as
a compatibility decision, not a routine refactor. Deprecate before removing an API. Reserve an unavoidable incompatible
supported-API change for a separately planned major release. Check source compatibility as well as binary linkage: for example,
overload resolution, defaults and exhaustive sealed-state matching can be
affected by an apparently additive change.

Preserve documented execution and lifecycle behavior: deterministic decisions
for the same state, input and explicit environment, transition ordering,
state-owned work and cancellation, rejected stale results, pending effects and
replay contracts. A bug fix may correct behavior that violated the contract;
record any changed defaults or observable behavior in release notes. Do not
promise scheduling or progress that depends on an external system, or exactly
once execution of arbitrary external side effects.

Review library API dumps (`./gradlew apiCheck` and deliberate `apiDump`),
behavior/regression and mutation tests, and an independent consumer of actual
published artifacts. The dumps are a review gate for BCV-supported JVM and KLIB
surfaces, not a proof of source compatibility, every behavior, every binary
caller or cross-toolchain KLIB ABI. Rehearse binary upgrades with preserved
consumer binaries on the supported host when applicable. The producer version
catalog and wrapper at a release tag describe the verified toolchain, not
an implied minimum or compatibility with every Kotlin/Compose/AGP release.
Use the [independent consumer and host profile](../../verification/published-consumer/README.md)
before changing the consumer toolchain.

## Saved state and recording compatibility

Use published-format compatibility alongside API compatibility. Keep reading
formats written by published versions, including prereleases; a format change
ships a previous-reader path, fixture, round-trip coverage, golden and updated
format inventory in the same change. Unknown newer formats are rejected
explicitly, never guessed. This follows the
[published compatibility policy](../internal/adr/2026-11-07-published-compatibility.md)
and [format freeze policy](../internal/adr/2026-10-01-format-freeze-policy.md).

Application serializers, machine definition identity/version and business
outbox remain application contracts. Migrate or invalidate checkpoints
deliberately when changing the definition; invalidating a screen snapshot
must preserve application-owned business outbox data. A display-only export
is never an executable typed recording. A reader accepting a historical file
does not by itself establish safe replay against changed application code.
Rehearse your own saved state and recordings.

## Upgrading from a prerelease

The first stable API baseline is not a promise of source or binary
compatibility with beta.4, earlier development builds, or upstream Koma.
See [upgrading from beta.4](migrating-from-beta4.md): removed DSL factories
require migration and recompilation. The
[frozen JVM consumer](../../verification/jvm-binary-upgrade/README.md) and
[historical pending-timer recording](../../verification/historical-recording/README.md)
exercise specific retained beta.4 paths, not exhaustive ABI or format coverage.

The stable baseline must record the same release commit, API dumps, format
fixtures and supported/verified target evidence. Verify signed Maven artifacts
after they are served from Maven Central. Compile checks, actual host tests,
real emulator/device execution and separate OS-specific artifacts are distinct
claims; report each at its actual evidence level.
