# Actron

[English](README.md) · [简体中文](README.zh-CN.md) · [繁體中文](README.zh-TW.md) · [日本語](README.ja.md)

![Actron](doc/assets/actron-chaos-to-order.png)

**Kotlin Multiplatform MVI with typed state machines.**

[![Maven Central version](https://img.shields.io/maven-central/v/io.github.roman-n1/actron-statechart)](https://central.sonatype.com/artifact/io.github.roman-n1/actron-statechart)

An MVI reducer with nested `when` expressions is often already a state machine. Actron makes the transitions explicit in a Kotlin DSL: the machine replaces the handwritten reducer, `MachineStore` executes it, and the UI sends actions and renders its published state. One definition also drives the graph, scenario tests and recorded history.

**[I Just Wanted to Improve MVI. I Ended Up with a State Machine and a Time Machine.](https://proandroiddev.com/i-just-wanted-to-improve-mvi-i-ended-up-with-a-state-machine-and-a-time-machine-73aa1d514993)** · Medium / ProAndroidDev

<details>
<summary>Articles in other languages</summary>

- [Русский · Хабр](https://habr.com/ru/articles/1120688/)
- [日本語 · Zenn](https://zenn.dev/roman_yarullin/articles/436034ec7193e0) / [Qiita](https://qiita.com/roman_yarullin/items/96567026af8d8cb1361d)
- [繁體中文 · iT 邦幫忙](https://ithelp.ithome.com.tw/articles/10425930)
- [Deutsch · DEV](https://dev.to/roman_yarullin/ich-wollte-nur-meinen-mvi-reducer-in-kotlin-aufraumen-jetzt-habe-ich-eine-zeitmaschine-4lkb)
- [Español · DEV](https://dev.to/roman_yarullin/solo-queria-ordenar-un-poco-mi-reducer-de-mvi-en-kotlin-y-acabe-construyendo-una-maquina-del-tiempo-4nc6)
- [हिन्दी · DEV](https://dev.to/roman_yarullin/main-to-bs-kotlin-men-apnaa-mvi-reducer-thoddaa-sudhaarnaa-caahtaa-thaa-ab-mere-paas-ttaaim-mshiin-hai-21f8)
- [한국어 · Velog](https://velog.io/@roman_yarullin/Kotlin으로-MVI-리듀서-좀-정리하려다-타임머신까지-만들었습니다)
- [Português do Brasil · TabNews](https://www.tabnews.com.br/romanyarullin/fui-so-dar-uma-arrumada-no-reducer-do-mvi-em-kotlin-e-acabei-fazendo-uma-maquina-do-tempo)

</details>

<a id="requests-and-results"></a>

## One example: city search

[Weather](examples/weather/README.md) is a Compose Multiplatform demo app. Type a city name, pause briefly, and see the matching cities. This is the machine from the article (the diagram simplifies the full implementation; retry also returns to `QueryChanged`).

![City Search state diagram from the article: Idle, QueryChanged, Debouncing, Loading, Success and Error](doc/assets/article-city-search-state-machine.png)

The `screenMachine` DSL uses `state` for the source state, `on` for the action type, and `target` for the next state. The following excerpt shows the debounce timer, the repository call and the guard for a successful response. In the actual definition, Loading also handles edits and failures.

```kotlin
state<CitySearchState.Debouncing>(id = StateId("Debouncing")) {
    on<CitySearchAction.ChangeQuery> {
        target { action ->
            CitySearchState.QueryChanged(query = action.query, revision = state.revision + 1)
        }
    }
    after(350.milliseconds) {
        target { CitySearchState.Loading(query = state.query, revision = state.revision) }
    }
}

state<CitySearchState.Loading>(id = StateId("Loading")) {
    onEnter {
        val result =
            requestAction<CitySearchAction>(
                onFailure = { CitySearchAction.Failed(state.revision, "Could not load cities. Try again.") },
            ) {
                CitySearchAction.Found(state.revision, repository.search(state.query.trim()))
            }
        dispatch(result)
    }
    on<CitySearchAction.Found> {
        guard("search-found-revision", "Results belong to an older search") { action ->
            action.revision == state.revision
        }
        target { action ->
            CitySearchState.Success(state.query, state.revision, results = action.results)
        }
    }
}
```

Complete source: [CitySearchMachine.kt](examples/weather/shared/src/commonMain/kotlin/actron/example/weather/feature/cities/presentation/CitySearchMachine.kt)

1. The UI dispatches `ChangeQuery`. `QueryChanged` sends blank input to `Idle`, otherwise enters `Debouncing`.
2. Each edit cancels the previous timer; after 350 ms of inactivity, the machine enters `Loading`.
3. `onEnter` calls the repository and dispatches `Found` or `Failed`. The Store commits transitions before running entry work.
4. Changing the query during loading cancels the previous entry. Activation ownership rejects stale entry results; a named revision guard also rejects an old result that reaches the current handler.
5. The UI renders `Success` or `Error` from `snapshot.context`. No separate handwritten reducer or UI-owned debounce is needed.

<a id="see-the-state-behind-the-screen"></a>
<a id="4-inspect-and-share-a-recorded-run"></a>

## Inspector and time travel

Enable **Debug panel** in Weather Settings. Select an action on the timeline to see state before/after, payload (when available), changes and the actual path on the generated graph.

![Inspector: Found transitions from Loading to Success](doc/assets/weather-inspector-event.png)

![Inspector: state diagram with executed transitions highlighted](doc/assets/weather-inspector-graph.png)

Step backward or forward through saved snapshots and see how the screen looked; inspection does not repeat network requests or timers. Export a recording, review the exported file for sensitive information before attaching it to a bug report, and import shared display files for view-only investigation. Compatible typed recordings can also be replayed with a trusted host; live continuation requires an appropriate checkpoint. [Recording and replay contract](examples/weather/README.md#session-history-and-replay).

![Weather time travel through recorded snapshots](doc/assets/weather-time-travel.gif)

Run the Weather demo from a checkout:

```sh
./gradlew :weather:desktopApp:run
```

<a id="2-which-kind-of-state-machine-do-you-need"></a>
<a id="several-machines-on-one-screen"></a>
<a id="3-a-machine-makes-decisions-io-runs-afterward"></a>

## What Actron gives you

- **State machines for different problems.** Flat machines, hierarchy/history, parallel regions and state-local child invocation; use `MachineGroup` for several independently owned features on the same screen. [Statechart DSL](actron-statechart/README.md)
- **Behavioral tests.** Typed scenarios, transition coverage, deterministic replay and [bounded finite-model audits](actron-test/finite-model-audit.md); test the machine the app runs. [Test guide](actron-test/statechart-testing.md)
- **Predictable work and Total Null Safe design.** State-owned timers and suspend entries, ordered action processing, non-null domain contracts with explicit absence. [Execution contract](doc/guides/machine-mvi.md) · [Absence policy](doc/guides/absence-policy.md)
- **Keep your architecture.** Optional Compose, Decompose, persistence and diagnostic adapters. Navigation, repositories and DI remain application concerns. [Integration guide](doc/guides/integrating-actron.md)
- **Privacy for shared recordings.** Optional typed privacy rules support field masking and consistent pseudonyms; they do not guarantee anonymity. [Recording privacy API](actron-timetravel/README.md#application-defined-privacy-for-shared-display-files)

## MCP Inspector for AI coding agents

The opt-in, checkout-only developer MCP exposes **read-only** inspection of authorized sessions and compatible typed recordings. Agents can find the first divergence; regression generation requires a trusted fixture and explicit correctness oracle, with generated source shared only for approved synthetic fixtures. It is not a production dependency or a general remote-control API. [MCP and CLI](tooling/actron-mcp/README.md) · [Agent skills](skills/README.md) · [Capability map](doc/guides/capabilities.md).

For a first result without an MCP client or Python SDK, export a closed example recording and read it through the CLI:

```sh
./gradlew :weather:debugTools:exportWeatherMcpFixture
python3 -S tooling/actron-mcp/cli.py --display-fixture examples/weather/debugTools/build/weather-mcp-fixture/receipt.json trace --after 0 --limit 64
```

The Gradle step needs the normal build toolchain; the read itself needs only Python's standard library. The output shows Loading → Success and an explicit observation gap. A closed display is read-only: it cannot execute a typed replay or generate regression source. Typed replay uses a separate trusted application host. See [CLI and MCP tools](tooling/actron-mcp/README.md).

## Platform support

UI-independent runtime for Android, iOS, desktop (macOS, Windows, Linux), JS/Wasm browsers and additional headless targets. There is also experimental evidence for Aurora OS, OpenHarmony/HarmonyOS NEXT, KasperskyOS and several Linux distributions; this is not equivalent to published OS-specific support. [Exact targets and evidence](doc/guides/platform-support.md).

<details>
<summary>Full platform and verification matrix</summary>

The runtime is UI-independent. The table distinguishes **published target families / repository verification** from **experimental platform receipts**; check the version you resolve from Maven Central. Module coverage differs; see the [exact Kotlin target matrix and evidence](doc/guides/platform-support.md).

| OS / target | Evidence and scope |
|---|---|
| Android | JVM runtime and Compose app; real emulator tests, lifecycle and process restoration |
| iOS | Native compilation and simulator execution; physical device not implied |
| macOS, Windows, Linux | JVM Desktop; Native macOS Arm64, Windows x64, Linux x64/Arm64; Linux Arm64 consumer compile check |
| Browser | Kotlin/JS and Wasm JS; Chromium and Safari, including mobile Safari simulator and JS fallback |
| WASI, tvOS, watchOS | Headless Native/Wasm targets as in the matrix; WASI runs on Node, Apple TV/watch consumer compilation |
| Aurora OS | Experimental: ARM64 Compose emulator; x64 core executed, Qt/Silica UI not confirmed |
| OpenHarmony / HarmonyOS NEXT | Experimental: OpenHarmony ARM64 Compose and ArkUI executed; Huawei NEXT HAP built, device runtime not confirmed |
| KasperskyOS | Experimental: ARM64 guest via Kotlin/JS + QuickJS/C bridge; Raspberry Pi UI package built, not run on the board |
| ALT Linux / openEuler | Experimental: Linux x64 native core executed in guests; UI not confirmed |
| Astra Linux SE 1.8.7 | Experimental: x64 native core executed in official UBI userspace on a shared host kernel; no desktop or guest-kernel evidence |
| RED OS / ROSA Linux | Not yet verified |

The niche-platform receipts do not imply separately published OS-specific artifacts or support for every UI framework. See [experimental platform evidence](doc/guides/platform-support.md#experimental-operating-system-evidence).

</details>

## Installation

Select a published [Actron BOM](https://central.sonatype.com/artifact/io.github.roman-n1/actron-bom) from Maven Central; use only the modules you need. The article example is from the current source checkout. Keep Inspector in debug/developer-only components and out of release artifacts. [Release boundary](doc/guides/release-boundary.md).

<details>
<summary>Complete Gradle setup (KMP, Android, debug/release and local checkout)</summary>

This README describes Actron at the current source revision. To run its examples as written,
use [a local checkout](#local-checkout). To consume a release, add `mavenCentral()` and select a
version of [Actron BOM on Maven Central](https://central.sonatype.com/artifact/io.github.roman-n1/actron-bom).
Use the API documentation for that published version; a checkout may contain newer APIs.

### Kotlin Multiplatform: production modules with BOM

The BOM aligns module and target-variant versions. Its debug and test entries are version constraints,
not selected dependencies; it does **not** add runtime modules or developer tooling. Declare only
the modules your application actually uses. Do not mix individual Actron versions with the BOM.
The BOM does not configure Kotlin, Gradle or AGP. The [version catalog](gradle/libs.versions.toml)
and [Gradle wrapper](gradle/wrapper/gradle-wrapper.properties) at the release tag describe the
verified producer toolchain, not minimum supported versions. For a different toolchain, run the
[host consumer profile](verification/published-consumer/README.md#host-toolchain-profile) and
then build and test your actual release application.

```kotlin
// Kotlin Multiplatform build.gradle.kts in your application
val actronVersion = "VERSION_FROM_MAVEN_CENTRAL"
val actronBom = "io.github.roman-n1:actron-bom:$actronVersion"

kotlin {
    sourceSets {
        commonMain.dependencies {
            implementation(project.dependencies.platform(actronBom))
            implementation("io.github.roman-n1:actron-statechart")
            // Optional production integrations:
            // implementation("io.github.roman-n1:actron-compose")
            // implementation("io.github.roman-n1:actron-decompose")
            // implementation("io.github.roman-n1:actron-persistence")
        }
        commonTest.dependencies {
            implementation(project.dependencies.platform(actronBom))
            implementation("io.github.roman-n1:actron-test")
        }
    }
}
```

### Android: normal release and separate developer Inspector

Use the BOM in your Android application's dependency configurations. The production app needs only
its chosen runtime modules. If you want the Compose Inspector, add the module **only** through
`debugImplementation`; it includes `actron-timetravel`. The test kit belongs to test configurations.
Apply the following block in the Android application module (`:app` or `:androidApp`, using
`com.android.application`). A shared module using the [Android-KMP library plugin](https://developer.android.com/kotlin/multiplatform/plugin#key-features-and-differences)
has one variant and no debug/release build types. Do not move Inspector into its `androidMain`
to compensate for the missing debug configuration.

```kotlin
// Android application build.gradle.kts
val actronVersion = "VERSION_FROM_MAVEN_CENTRAL"
val actronBom = "io.github.roman-n1:actron-bom:$actronVersion"

dependencies {
    implementation(platform(actronBom))
    implementation("io.github.roman-n1:actron-statechart")
    implementation("io.github.roman-n1:actron-compose") // if using Compose
    // implementation("io.github.roman-n1:actron-decompose") // optional
    // implementation("io.github.roman-n1:actron-persistence") // optional

    debugImplementation(platform(actronBom))
    debugImplementation("io.github.roman-n1:actron-timetravel-compose")

    testImplementation(platform(actronBom))
    testImplementation("io.github.roman-n1:actron-test")
}
```

Put the Inspector, recorder, owner consent and any developer transport integration in
`src/debug`, including debug-only manifest entries. Never refer to these types from `src/main`,
`commonMain` or an ordinary release module. On other KMP targets, keep developer tooling in a
separate development-only composition root, module or application; Android's `debugImplementation`
is not a common source-set configuration. A released app must not contain the Inspector listener,
registry, MCP/agent action bridge or replay controls. The MCP server itself is checkout-only
developer tooling, not a Maven runtime dependency. Application-owned StateFlow/dispatch and
checkpoint persistence remain normal production APIs; telemetry adapters are separate explicit
opt-ins, not dependencies of the core.

Verify the actual release (replace `:app` and the APK path with yours):

```sh
./gradlew :app:dependencies --configuration releaseRuntimeClasspath
./gradlew :app:assembleRelease
apkanalyzer dex packages --defined-only app/build/outputs/apk/release/app-release.apk
apkanalyzer manifest print app/build/outputs/apk/release/app-release.apk
```

Check that developer modules and their actual classes/manifest entries are absent. `apkanalyzer`
is part of the Android SDK command-line tools; use its full SDK path if it is not on your PATH.
A runtime flag or minifier alone is not evidence. See [physical release isolation](doc/guides/release-boundary.md)
for the verified binary and dependency checks and the separate Android witness.

### Checkout-only typed agent actions (JVM synthetic witness)

Controlled agent actions are a separate checkout-only debug-runtime witness, **not an Actron
Maven coordinate, not in the BOM, and not a production or Android/iOS API**. The ordinary
release and Compose Inspector dependency examples above remain unchanged. Version 3 MCP
stays read-only; the separate local JVM version-4 fixture uses the same protected TLS
endpoint, a finite typed allow-list and a fresh, separate owner write decision. See the
[controlled action integration recipe](verification/inspector-action-transport-fixture/README.md)
and [physical release boundary](doc/guides/release-boundary.md). Run the independent witness
with an existing MCP SDK Python environment:

```sh
scripts/verify_checkout_protected_actions.sh /path/to/actron-mcp-venv/bin/python
```

A neutral denial or `unknown_delivery` is not proof of rejected admission; do not retry an
action blindly. There is no cross-device or arbitrary production-app integration claim.

### Local checkout

To use the Actron source checkout, add `includeBuild("../actron")` to your
application's `settings.gradle.kts`. Gradle substitutes the local projects for the
matching Maven coordinates.

</details>

<details>
<summary>Runnable Kotlin quick starts and Store lifecycle</summary>

## 1. A Store for a counter

For an ordinary screen, declare the rules directly when constructing `MachineStore`. Read
the immutable `state` and propose its replacement with `target`. Supply the initial state
once; no separate node IDs or reducer registration strings are needed. This convenience
factory is available in the checkout (not the published beta.4).

<!-- compiled-quick-start -->
```kotlin
import actron.core.Action
import actron.statechart.machine.*
import kotlinx.coroutines.CoroutineScope

data class CounterState(val count: Int = 0)
sealed interface CounterAction : Action {
    data object Increment : CounterAction
    data object Decrement : CounterAction
}

fun counterStore(scope: CoroutineScope) =
    MachineStore<CounterState, CounterAction, Nothing>(
        id = DefinitionId("counter"),
        version = DefinitionVersion("1"),
        initial = CounterState(),
        scope = scope,
    ) {
        state<CounterState> {
            on<CounterAction.Increment> {
                target { state.copy(count = state.count + 1) }
            }
            on<CounterAction.Decrement> {
                target { state.copy(count = (state.count - 1).coerceAtLeast(0)) }
            }
        }
    }
```

Create the Store once for its owner's lifetime. `store.dispatch(CounterAction.Increment)`
queues an action and starts a lazy store; it does not wait for the new state. Collect
`store.state` and render `snapshot.context.count`. Call `store.close()` when the owner is
destroyed. `Nothing` means this machine emits no one-time events.

For Compose, import `actron.compose.collectAsUiState` and `androidx.compose.runtime.getValue`.
Inside a composable, `val snapshot by store.state.collectAsUiState()` collects on Main even
if the machine processes on a background dispatcher. The platform must provide
`Dispatchers.Main` and create its composition on the UI thread. This is independent of
`scope`, which supplies the entry execution context and lifetime.

The queue preserves acceptance order per machine. A single-thread dispatcher or Main also
pins processing to one physical thread; Default/IO pools still process inputs sequentially,
but may use different threads. See the [full threading contract](doc/guides/machine-mvi.md).

When you need to reuse a definition, test decisions without a Store, attach a recorder or
configure the executor, write exactly the same rules in `screenMachine` and run the
definition with `MachineStore(machine = counterMachine, context = CounterState(), scope = scope)`.
The initial value of the definition identifies its initial type; each Store supplies its own
instance data. Definition IDs and versions remain explicit for recordings.

<!-- compiled-counter-definition -->
```kotlin
import actron.statechart.machine.*

val counterMachine = screenMachine<CounterState, CounterAction, Nothing>(
    id = DefinitionId("counter"),
    version = DefinitionVersion("1"),
    initial = CounterState(),
) {
    state<CounterState> {
        on<CounterAction.Increment> {
            target { state.copy(count = state.count + 1) }
        }
        on<CounterAction.Decrement> {
            target { state.copy(count = (state.count - 1).coerceAtLeast(0)) }
        }
    }
}
```

The low-level Store engine is not an application DSL. For retained components, pass your
definition to [`retainedMachine`](actron-decompose/README.md).


### A state's own fields

Inside `state<SearchState.Loading>`, `state` is a `Loading`, even though the
machine can hold any `SearchState`. The guard, target factory, and entry can
read `query` without a cast. The target can still return the sibling `Ready`.
Here, explicit node IDs survive a Kotlin class rename, and the guard's label
explains why a result was ignored.

The same concrete source type is available to `always`, `after`, and a
state-local `onEvent`. A machine-wide `onEvent` instead receives the common
state type, because it can run from any of the screen's states.

<!-- compiled-screen-state -->
```kotlin
import actron.core.Action
import actron.statechart.StateId
import actron.statechart.machine.DefinitionId
import actron.statechart.machine.DefinitionVersion
import actron.statechart.machine.screenMachine

sealed interface SearchState {
    data class Loading(val query: String) : SearchState
    data class Ready(val items: List<String>) : SearchState
}

data class Found(val query: String, val items: List<String>) : Action

fun searchMachine(query: String, search: suspend (String) -> List<String>) =
    screenMachine<SearchState, Found, Nothing>(
        id = DefinitionId("search"),
        version = DefinitionVersion("1"),
        initial = SearchState.Loading(query),
    ) {
        state<SearchState.Loading>(id = StateId("search-loading")) {
            onEnter {
                dispatch(Found(state.query, search(state.query)))
            }
            on<Found> {
                guard("query-matches") { action -> action.query == state.query }
                target { action -> SearchState.Ready(action.items) }
            }
        }
        state<SearchState.Ready>(id = StateId("search-ready"))
    }
```

## Component lifetime

With Decompose, `actron-decompose` creates, retains and starts the Store in one call:

```kotlin
import actron.decompose.retainedMachine

// Using counterMachine from the quick start:
val store = componentContext.retainedMachine(
    key = "counter",
    machine = counterMachine,
    initial = CounterState(),
    coroutineContext = Dispatchers.Default,
)
```

The InstanceKeeper owns the Store and its entry scope. Component recreation reuses them;
keeper destruction closes them. Entry blocks must not capture the old component or its lifecycle
scope. Recording and checkpoint restoration are optional parameters of the same call.
See [Decompose integration](actron-decompose/README.md).

</details>

<details>
<summary>Module reference and deeper reading</summary>

## Skills for your AI

Start with the [capability map](doc/guides/capabilities.md): choose a job, runnable example,
and the corresponding agent skill. Start agents with [skills/README.md](skills/README.md).
The repository provides focused skills: [modeling and integration](skills/actron-model/SKILL.md),
[migration planning and implementation](skills/actron-migrate/SKILL.md),
[state-space minimization](skills/actron-minimize/SKILL.md), [testing](skills/actron-test/SKILL.md), and [inspection/replay](skills/actron-inspect/SKILL.md).
Ask the agent to read the relevant `SKILL.md`; installation is optional.
For a first test, start with the [Machine testing quick start](actron-test/statechart-testing.md#quick-start-test-the-machine-the-app-runs)
and the executable Weather debounce scenario it links to.

For work inside this repository, read [AGENTS.md](AGENTS.md) first.

## Modules

Every library module has its own README with setup, examples and its contract.

| Module | Purpose |
|---|---|
| [actron-bom](build-logic/README.md#version-alignment-bom) | Version constraints only; does not add runtime or debug modules |
| [actron-decompose](actron-decompose/README.md) | Retained machine setup, lifecycle observation and [session restoration](actron-decompose/session.md) |
| [actron-compose](actron-compose/README.md) | `ViewStore`, state rendering, transient events and [pending effects](actron-compose/pending-effects.md) |
| [actron-test](actron-test/README.md) | [Machine testing](actron-test/statechart-testing.md), [finite model audit](actron-test/finite-model-audit.md), Store helpers and [trace export](actron-test/timetravel-export.md); test source sets only |
| [actron-statechart](actron-statechart/README.md) | Machine DSL, [Store runtime](actron-statechart/core.md), validation, diagrams, [ordered journals](actron-statechart/observability.md), [opt-in logging](actron-statechart/logging.md) and [optional causal tracing](actron-statechart/diagnostics.md) |
| [actron-diagnostics-sdk](actron-diagnostics-sdk/README.md) | Optional OpenTelemetry and Sentry adapters for JVM/Android |
| [actron-diagnostics-crashlytics](actron-diagnostics-crashlytics/README.md) | Optional Android Crashlytics adapter |
| [actron-persistence](actron-persistence/README.md) | Current checkpoint codecs and restoration without debug tooling |
| [actron-timetravel](actron-timetravel/README.md) | Recording, codecs, checkpoints, replay and isolated branches |
| [actron-timetravel-compose](actron-timetravel-compose/README.md) | Inspector UI and group replay/experiment controls |
| [weather](examples/weather/README.md) | Compose Multiplatform MVI weather app with a live API and resizable debug panel; not a published library |

## Project

Actron is an independent fork of [Koma](https://github.com/koma-kt/koma).
Maven artifacts use the `io.github.roman-n1` group and Kotlin packages use `actron.*`.

## Contributing and deeper reading

- [Kotlin code style](doc/guides/code-style.md): `./gradlew ktlintCheck` to verify, `./scripts/format-kotlin.sh` to format the entire repository.

- [API stability and compatibility (1.x)](doc/guides/api-stability.md): supported APIs, compatibility guarantees and experimental surfaces.
- [Upgrading from beta.4](doc/guides/migrating-from-beta4.md): consolidated DSLs and compatibility limits.
- [Machine MVI guide](doc/guides/machine-mvi.md): decisions, commands, lifetime and execution policies.
- [State modeling cookbook](doc/guides/state-cookbook.md): what belongs in state, paged selection, and ViewModel migration.
- [Absence policy](doc/guides/absence-policy.md): non-null API contracts, platform boundaries and CI enforcement.
- [Device resource budgets](verification/resource-soak/README.md): required Android/iOS soak runs, resource cleanup, memory plateau and commit latency reports.
- [Internal documentation](doc/internal/README.md): architecture, decisions, review evidence and roadmap.
- [IntelliJ plugin](tooling/intellij-plugin/README.md): K2 gutter, model Find Usages and diagram navigation.
- [Build conventions](build-logic/README.md): Maven Central release setup, BOM version alignment and CI cost controls.
- Validation: `./gradlew jvmTest apiCheck checkDebugGraph`; the CI also tests Android, iOS, JS and Wasm.
- Published artifacts: `scripts/verify-published-consumer.sh jvm` builds an
  [independent Maven consumer](verification/published-consumer/README.md); CI also compiles its
  Android, JS, Wasm and iOS variants.

</details>

Actron is an independent fork of [Koma](https://github.com/koma-kt/koma). Thanks to Hiroyuki Kusu and the Koma contributors.
