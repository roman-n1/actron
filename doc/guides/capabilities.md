# What can I do with Actron?

Start with a job, not a module name. Choose the [platform](platform-support.md) and
the dependency appropriate for the job. The runtime works independently of Compose
or Decompose; test and debug tools need not enter a production build.

## Pick the version you are using

- **Published beta.4:** [versioned README](https://github.com/roman-n1/actron/tree/v1.0.0-beta.4),
  [versioned testing guide](https://github.com/roman-n1/actron/blob/v1.0.0-beta.4/actron-test/statechart-testing.md).
  Read those references if your app resolves that release from Maven Central.
- **Checkout:** The commands below run against the current source, not a published
  version with the same version string. Use the root Gradle wrapper (and JDK 21+
  where specified). [Local installation](../../README.md#local-checkout) explains
  how a consumer can substitute the sources.
- **Experimental receipt:** The linked verification page records precisely what
  built or ran. A successful package build or host test is not a target runtime
  receipt and is not a published Maven variant.

## Design, implement and simplify

| I want to… | Start here | Try it in a checkout / what to look for |
| --- | --- | --- |
| Model a screen with typed state, actions and effects | [Direct screen Store](../../README.md#1-a-store-for-a-counter), [Machine DSL](../../actron-statechart/README.md), [MVI guide](machine-mvi.md) | [Weather](../../examples/weather/README.md): the search has named guards, virtual-time-friendly debounce and state-owned work. |
| Choose flat, hierarchical, parallel or grouped machines | [Two definition DSLs](../../actron-statechart/README.md#choosing-the-definition-dsl), [State cookbook](state-cookbook.md) | Structure comes from the declaration, not a kind flag; inspect Weather's independent MachineGroup routes. |
| Derive display values without another mutable state or required UI framework | [Optional host guidance](machine-mvi.md#optional-navigation-and-di-hosts) | `./gradlew :actron-statechart:jvmTest --tests '*HostNeutralProjectionTest' :weather:shared:jvmTest --tests '*CityWeatherComponentStateTest'`. Independent collectors, state conflation, separate events and latest-value reads. AppState, Voyager and Koin are optional app choices, not shipped adapters. |
| Find invalid or structurally unreachable declarations | [Graph diagnostics](../../actron-statechart/README.md#automatic-graph-diagnostics) | Run `./gradlew :actron-statechart:jvmTest`. Structural analysis is conservative; opaque guards and incomplete exploration do not prove behavioral reachability. |
| Prove two configurations are different, or simplify a finite model | [Finite model audit](../../actron-test/finite-model-audit.md) | `./gradlew :actron-test:jvmTest --tests '*FiniteModelAudit*Test'`. See legal entry paths, classes and the shortest distinguishing continuation with the first differing observation. Checkout-only API. |
| Inspect a finite model audit in a local CLI | [Checkout finite audit CLI](../../actron-test/finite-model-audit.md#inspect-the-checkout-fixture-from-a-local-cli) | Actual synthetic Machine table uses the existing auditor; structured reachable paths, equivalence and shortest distinguishing continuation. No MCP SDK or new recording format. |
| Sketch a new flat chart before writing Kotlin | [Flat editor](../../tooling/flat-chart-editor/README.md) | `bash tooling/flat-chart-editor/test.sh` (JDK 21+). Follow the guide to open the editor. It validates and generates a new file, but does not parse a Kotlin machine. |

## Test the behavior that matters

| I want to… | Start here | Try it in a checkout / what to look for |
| --- | --- | --- |
| Verify that a real screen waits, cancels and retries correctly | [Machine testing quick start](../../actron-test/statechart-testing.md#quick-start-test-the-machine-the-app-runs) | `./gradlew :weather:debugTools:jvmTest --tests '*CitySearchScenarioTest'`. A fake repository is called exactly at the 350ms boundary, without real I/O. |
| Generate scenarios from data and check invariants | [Model-based testing](../../actron-test/statechart-testing.md#model-based-testing), [coverage and artifacts](../../actron-test/statechart-testing.md#coverage-targets-payloads-and-ci-artifacts) | `./gradlew :actron-test:jvmTest --tests '*ModelBasedTest'`. Report visited states, real guard decisions and counterexamples, not just a green coverage percentage. |
| Check bounded exploration, temporal rules and executor schedules | [Temporal and schedule guide](temporal-schedules-and-profiling.md), [bounded oracle](../../actron-test/src/commonTest/kotlin/actron/statechart/test/BoundedExplorationOracleTest.kt) | `./gradlew :actron-test:jvmTest --tests '*BoundedExplorationOracleTest'`. Same graph and clock, different request revision: one reply is handled, another ignored. Bounded and sampled results are not exhaustive proofs. |
| Check deterministic replay without timers or repository calls repeating | [Replay and inspection](../../actron-timetravel/README.md#inspecting-a-run) | `./gradlew :actron-statechart:jvmTest --tests '*ReplayDeterminismTest'`. Replay the accepted input order; not a claim that two live races schedule identically. |
| Detect behavioral drift even when graph and coverage are equal | [Behaviour review fixture](../../verification/behaviour-review/README.md) | `./gradlew :behaviour-review:exportBehaviour` and `bash scripts/verify-search-guard-drift.sh`. Compare the first differing observation; a missing side is incomplete. Explicit fixture projection, not arbitrary cross-version equivalence. |
| Restore a screen without requiring Decompose | [Persistence](../../actron-persistence/README.md), [Android saved state test](../../actron-persistence/src/androidDeviceTest/kotlin/actron/persistence/android/SavedScreenStoreTest.kt) | The device test restores a fresh Activity/ViewModel from a Bundle, then handles Clear from the restored Result. A cold Editing state ignores Clear. This is not a separate process-death witness. |

## Observe, debug and share

| I want to… | Start here | Try it in a checkout / what to look for |
| --- | --- | --- |
| Debug an actual screen, see graph/transition and before/after state | [Inspector](../../actron-timetravel-compose/README.md), [Weather](../../examples/weather/README.md) | `./gradlew :weather:desktopApp:run`. Enable Debug panel, search for a city, select a timeline step and open Graph. |
| Reproduce a bug without a live device or live I/O | [Portable recordings](../../actron-timetravel/README.md#portable-recordings-for-inspection), [test trace export](../../actron-test/timetravel-export.md) | Weather Export/Import opens a view-only recording. Checkout supports typed application privacy rules and exact local-file previews. History does not rerun HTTP or timers. Use synthetic/redacted values when sharing. |
| Host independent saved screens in Android Navigation 3 | [Optional Navigation 3 host](../../actron-persistence/README.md#optional-android-navigation-3-host) | Existing savedScreenStore with entry-scoped ViewModel, unique instance keys, real process restoration witness. Navigation remains app-owned; no runtime dependency. |
| Continue from a saved executor checkpoint | [Saving/restoring an executor](../../actron-timetravel/README.md#saving-and-restoring-an-executor), [Decompose sessions](../../actron-decompose/session.md) | Use Weather's Continue from here and session contract. View-only imported history is not an executable restoration seed. |
| Inspect causal traces and connect backend tools | [Observability](../../actron-statechart/observability.md), [diagnostics](../../actron-statechart/diagnostics.md), [SDK adapters](../../actron-diagnostics-sdk/README.md), [Crashlytics adapter](../../actron-diagnostics-crashlytics/README.md) | Enable the intended opt-in trace adapter in a debug configuration; verify redaction before exporting. A bounded journal should report gaps, not invent missing events. |
| Correlate actual repository work across independent Stores | [Application-owned repository tracing](../../actron-statechart/diagnostics.md#correlating-application-owned-repository-work) | Pass explicit Store/command identity into the repository; the checkout JVM witness checks cancellation, stale results, success, failure and eviction. No automatic payload capture or generic repository protocol. |
| Inspect a closed fixture via CLI or MCP, or an explicitly approved live synthetic City Search display via MCP | [Developer Inspector fixture](../../tooling/actron-mcp/README.md) | Export a closed receipt, use `cli.py --display-fixture <receipt> state` or query MCP; run the protected local Store witness for live MCP only. Explicit gaps; no replay from displays, production attachment, remote commands or published API. |
| Verify a selected typed replay offline without MCP | [Local replay CLI](../../verification/developer-replay/README.md#local-cli-without-mcp) | Use `list`, `step`, `verify`, `regression` through the same trusted application host; structured JSON and divergence exit code. View-only records cannot replay or generate source. Checkout-only. |
| Verify a separate opt-in JVM app with two owner-approved machine instances | [Local developer consumer witness](../../tooling/actron-mcp/README.md#separate-jvm-consumer-witness-local-developer-verification-only) | `:developer-replay:verifyLocalInspectorConsumer`; a checkout-only local verification target, not a released app-integration API or cross-device transport. |
| Verify authenticated read-only MCP for a separate opt-in JVM app | [Protected JVM consumer witness](../../tooling/actron-mcp/README.md#separate-protected-jvm-consumer-witness-loopback-only) | `:developer-replay:verifyProtectedInspectorConsumer`; mutual TLS loopback, exact local consent, bounded snapshots and revocation. Checkout-only; no generic Android/iOS/browser or released integration claim. |
| Verify an explicitly consented typed action and exact receipt via MCP | [Checkout-only protected action fixture](../../verification/inspector-action-transport-fixture/README.md) | `scripts/verify_checkout_protected_actions.sh /path/to/mcp-venv/bin/python`; one protected JVM loopback session, separate read/write grants, actual bounded admission and terminal receipts, revoke and cancellation controls. No Maven/BOM artifact, arbitrary app or cross-device support. |
| Verify authenticated read-only MCP for a separate opt-in Android app | [Independent Android consumer witness](../../tooling/actron-mcp/README.md#independent-android-consumer-witness-disposable-emulator-only) | `-Pactron.inspector.androidWitness=on`; actual owner Compose UI and three real Stores, background revocation, release DEX/manifest/classpath and ordinary app smoke. Disposable emulator only. |
| Check physical release isolation | [Release boundary](release-boundary.md) | The normal Maven consumer and release preparation reject debug dependencies, binary developer classes and direct transport references; actual Android release DEX/manifest/runtime classpath are checked separately. |
| Diagnose ignored synthetic machine inputs via CLI or MCP | [Causal decision fixture](../../tooling/actron-mcp/README.md#causal-decision-diagnosis-closed-cpu-only-synthetic-witness) | Actual engine observer explains stale commands, guard decisions and exact transition/parent/root identity. `cli.py --causal-fixture <owner-selected-file> explain 6` reads the same evidence without MCP. Bounded closed evidence only; not live app diagnostics. |
| Navigate the graph next to Kotlin source in an IDE | [Actron Split plugin](../../tooling/intellij-plugin/README.md) | `./gradlew -p tooling/intellij-plugin buildPlugin test`; export the Weather City Search Retry preview using the guide. Install the plugin ZIP explicitly; this is not a Maven runtime dependency. |

## Platforms and distribution

The [target matrix](platform-support.md) distinguishes Kotlin targets, published module
variants, host consumer compilation and runtime tests. The
[published consumer verification](../../verification/published-consumer/README.md)
builds an isolated local Maven repository from the checked-out sources and compiles
a separate consumer. It does not prove that the public beta has identical APIs.

Experimental examples have separate evidence and limits:

- [Aurora Compose smoke with Actron](../../verification/compose-ports/aurora/actron/README.md):
  an ARM64 emulator receipt, not a released Aurora artifact.
- [OpenHarmony native host](../../verification/native-host/README.md#openharmony-runtime-receipt-2026-12-24):
  signed ArkUI HAP on OpenHarmony ARM64, distinct from Huawei HarmonyOS NEXT and Tencent Compose.
- [Tencent Compose / Skiko text-shaping witness](../../verification/compose-ports/harmony/skiko-compatibility.md):
  opt-in verified OpenHarmony native text paths, not a released Huawei target.
- [Qt inspector](../../verification/qt-inspector/README.md): consult the verification
  scope separately; a host test or shared selection model is not a Qt/Aurora runtime acceptance.

## Work with your agent

Read [Skills for your AI](../../skills/README.md). For development of Actron itself,
use [Actron EGM](../../skills/actron-egm/SKILL.md); consumer projects use their own
development process. For each task use the version
resolved by your app:

- `$actron-model`: decide which machine and execution boundary to use.
- `$actron-minimize`: remove invalid combinations; choose an observation contract,
  identify legal entries, audit a finite table and replay counterexamples.
- `$actron-test`: write a real regression with typed inputs, controlled time and invariants.
- `$actron-inspect`: use graphs, journals and recordings without invoking live handlers.
- `$actron-migrate`: migrate one vertical slice with the actual application as the test boundary.

Ask the agent for a reproducible counterexample and explicit limits when it proposes
a simplification. A state label, an equal screenshot, or an unexplored path is not a proof.

When changing a capability, update its module guide, runnable example and relevant
skill, then update this map. Keep release and checkout scopes separate.
