# Actron

[English](README.md) · [简体中文](README.zh-CN.md) · [繁體中文](README.zh-TW.md) · [日本語](README.ja.md)

![Actron — actions and states turn tangled behavior into an ordered graph.](doc/assets/actron-chaos-to-order.png)

**Kotlin Multiplatform MVI with typed state machines.**

[![Maven Central version](https://img.shields.io/maven-central/v/io.github.roman-n1/actron-statechart)](https://central.sonatype.com/artifact/io.github.roman-n1/actron-statechart)

Describe states, actions and transitions in Kotlin. Actron processes actions in order,
publishes state, and runs suspending entry work such as network requests. The same machine definition
supports diagrams, tests, recordings and replay.
**[MCP Inspector for coding agents](#mcp-inspector-for-ai-coding-agents)** connects
that evidence to agent-assisted debugging (opt-in developer tooling).

A screen has three parts:

| Part | Responsibility |
|---|---|
| `screenMachine` | Declares the screen states, allowed transitions and cancellable entry work |
| `MachineStore` | Queued execution, observable snapshots and command/timer lifetimes |
| Screen | Sends actions and renders the state published by the Store |

The UI sends actions and reads `snapshot.context`. Only machine decisions change state.
An entry calls its repository and sends the result back with `dispatch`.

[Start with `screenMachine`](#1-a-store-for-a-counter) · [Debounced search](#requests-and-results) ·
[MCP Inspector](#mcp-inspector-for-ai-coding-agents) · [Platform support](#platform-support) · [Installation](#installation) ·
[Weather demo](#see-the-state-behind-the-screen) ·
[Agent skills](#skills-for-your-ai) · [Modules](#modules)

[I Just Wanted to Improve MVI. I Ended Up with a State Machine and a Time Machine.](https://proandroiddev.com/i-just-wanted-to-improve-mvi-i-ended-up-with-a-state-machine-and-a-time-machine-73aa1d514993)
The ProAndroidDev article follows a city search in the Weather demo, from cancelling stale requests to replaying a bug report.

<details>
<summary>Read the article in other languages</summary>

- [Русский · Хабр](https://habr.com/ru/articles/1120688/)
- [日本語 · Zenn](https://zenn.dev/roman_yarullin/articles/436034ec7193e0) / [Qiita](https://qiita.com/roman_yarullin/items/96567026af8d8cb1361d)
- [繁體中文 · iT 邦幫忙](https://ithelp.ithome.com.tw/articles/10425930)
- [Deutsch · DEV](https://dev.to/roman_yarullin/ich-wollte-nur-meinen-mvi-reducer-in-kotlin-aufraumen-jetzt-habe-ich-eine-zeitmaschine-4lkb)
- [Español · DEV](https://dev.to/roman_yarullin/solo-queria-ordenar-un-poco-mi-reducer-de-mvi-en-kotlin-y-acabe-construyendo-una-maquina-del-tiempo-4nc6)
- [हिन्दी · DEV](https://dev.to/roman_yarullin/main-to-bs-kotlin-men-apnaa-mvi-reducer-thoddaa-sudhaarnaa-caahtaa-thaa-ab-mere-paas-ttaaim-mshiin-hai-21f8)
- [한국어 · Velog](https://velog.io/@roman_yarullin/Kotlin으로-MVI-리듀서-좀-정리하려다-타임머신까지-만들었습니다)
- [Português do Brasil · TabNews](https://www.tabnews.com.br/romanyarullin/fui-so-dar-uma-arrumada-no-reducer-do-mvi-em-kotlin-e-acabei-fazendo-uma-maquina-do-tempo)

</details>

Actron is useful when cancellation, retries, timers or concurrent workflows are part of the
feature's behavior. A counter can use one state; a loading screen can use sealed phases;
more complex workflows can add hierarchy or parallelism. Navigation, repositories and DI
remain application concerns.

**Total Null Safe by design.** Actron's domain values and API contracts are non-null.
Lifecycle phases and domain outcomes model absence explicitly. Source and compiler checks
enforce this policy across the library, examples, tests and tooling in CI. Nullable platform
and dependency APIs are normalized at their boundaries; see the
[null-free API and enforcement policy](doc/guides/absence-policy.md) for the exact scope.

## What Actron gives you

- **One model for execution and tools.** Typed transitions are data: the same definition drives the Store, state graph, diagnostics, coverage and model-based tests. Choose a simple screen, nested/parallel statecharts or groups of machines.
- **Predictable asynchronous work.** Each Store processes accepted actions in order. Entry work and timers have owners; stale command results are rejected, and cancellation follows the state/component lifetime.
- **Debug what really happened.** The Inspector shows before/after state, transitions, command lineage and observation gaps. Record, step through, compare and replay a run without reissuing live I/O. Optional typed recording privacy rules support redaction and consistent identity aliases for sharing.
- **Test behavior, not just lines.** [Typed scenarios and model-based tests](actron-test/statechart-testing.md), [finite-model audit](actron-test/finite-model-audit.md), deterministic replay and actionable counterexamples help find invalid or redundant behavior. A bounded audit is not a proof of an arbitrary application.
- **Keep your architecture.** Optional Compose, Decompose, checkpoint persistence, Android Navigation 3 integration and diagnostic adapters. No mandatory navigation or DI framework; no developer transport in ordinary release artifacts.
- **Work with AI agents.** [MCP Inspector](#mcp-inspector-for-ai-coding-agents), [SDK-free CLI](tooling/actron-mcp/README.md#inspect-the-closed-display-without-mcp), [agent skills](skills/README.md) and [Actron Split](tooling/intellij-plugin/README.md) connect the machine model to development tools.

## Platform support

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

## MCP Inspector for AI coding agents

**Inspect machine behavior, find the first divergence, and reproduce a bug from its recording.**
The developer MCP server adapts Actron's Inspector and typed replay to structured,
read-only tools for coding agents:

- Observe a supported owner-approved live developer session: inspect committed states,
  transitions and explicit observation gaps. Inspect separate causal decision evidence
  to trace command/timer lineage and identify stale results.
- Import a tester-selected typed recording, step through it and verify replay against
  an explicitly registered machine definition and version. Report the first observed
  difference, including context or effect changes hidden by the display projection.
- Obtain an executable regression test when a trusted application fixture supplies an
  explicit correctness oracle. Share generated source only for approved synthetic
  fixtures. A matching replay or a difference alone is not proof of correctness.

For a first result without an MCP client or Python SDK, export a closed example recording and read it through the CLI:

```sh
./gradlew :weather:debugTools:exportWeatherMcpFixture
python3 -S tooling/actron-mcp/cli.py --display-fixture examples/weather/debugTools/build/weather-mcp-fixture/receipt.json trace --after 0 --limit 64
```

The Gradle step needs the normal build toolchain; the read itself needs only Python's standard library. The output shows Loading → Success and an explicit observation gap. A closed display is read-only: it cannot execute a typed replay or generate regression source. Typed replay uses a separate trusted application host. See [CLI and MCP tools](tooling/actron-mcp/README.md).

The separate [checkout-only protected action witness](verification/inspector-action-transport-fixture/README.md) verifies separately consented typed commands and exact receipts in an isolated debug JVM runtime. It is not a released application-control API, is not in the BOM, and does not add transport or control code to normal release binaries.

Try the supported **offline Weather QA demo** from a checkout:

```sh
./gradlew :weather:debugTools:runOfflineWeatherInspector
```

Choose **Start QA typed recording** (not the ordinary **Start demo**), run a
synthetic search, preview the selected snapshot, and confirm a local file save. The preview stays frozen if the search
finishes before confirmation. Follow the [developer replay guide](verification/developer-replay/README.md)
to select that exact file and register your own machine's serializers and display projection;
see the [MCP server setup and tools](tooling/actron-mcp/README.md).
The QA example demonstrates recording and replay; the separate synthetic fixture demonstrates
compiled regression generation with an explicit oracle.

If a typed file cannot be admitted, use a developer host and importer compatible with
the tester’s recorded definition/version; check the local launcher and classpath before
calling it a damaged recording.

This is opt-in, checkout-only developer tooling, not a published runtime dependency.
The ordinary application and protected observer do not acquire a raw export path, new
network listener or remote command capability. View-only redacted history is useful for
inspection but is not executable replay; protect raw typed files as application data.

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

## Requests and results

Use the same `screenMachine` for a real screen. In [Weather's city search](examples/weather/shared/src/commonMain/kotlin/actron/example/weather/feature/cities/presentation/CitySearchMachine.kt),
a nonblank edit enters `Debouncing`. The timer belongs to that state, not to the UI:

```kotlin
state<CitySearchState.Debouncing>(id = StateId("Debouncing")) {
    on<CitySearchAction.ChangeQuery> {
        target { action -> CitySearchState.QueryChanged(query = action.query, revision = state.revision + 1) }
    }
    after(350.milliseconds) {
        target { CitySearchState.Loading(query = state.query, revision = state.revision) }
    }
}
```

A new edit exits `Debouncing` and cancels its timer. If the timer fires first, the Store
commits `Loading` and then runs its `onEnter` block. The repository is injected when creating
the machine. The entry sends the result back as an action:

```kotlin
onEnter {
    val result = requestAction<CitySearchAction>(
        onFailure = { CitySearchAction.Failed(state.revision, "Could not load cities. Try again.") },
    ) {
        CitySearchAction.Found(state.revision, repository.search(state.query.trim()))
    }
    dispatch(result)
}
```

The `Loading` state also declares `ChangeQuery` locally. Leaving it cancels the old request, and
the Store ignores a result from an entry that is no longer active.
[Weather's `requestAction` helper](examples/weather/shared/src/commonMain/kotlin/actron/example/weather/core/mvi/RequestAction.kt)
propagates cancellation and maps request failures to actions. Keep guards and targets synchronous
and use `onEnter` for suspending work. On restore, a pending entry restarts with its saved state.

Sometimes the action should restart the current state without changing its data. In the
[Weather screen machine](examples/weather/shared/src/commonMain/kotlin/actron/example/weather/feature/weather/presentation/CityWeatherMachine.kt),
`on<WeatherScreenAction.Refresh> { reenter() }` exits and re-enters the same state, so
`onEnter` emits a fresh request to update the child machines. Use `onEvent` instead when an
action should emit an event without restarting the state. A screen with no events can use
`Nothing`. See the [request and threading contract](doc/guides/machine-mvi.md).

Use `store.event` for transient events. If the UI must still handle an effect after recreation
while the Store stays alive, opt into retention and use
[`CollectPendingEffects(store.pendingEffects)`](actron-compose/pending-effects.md#collect-and-acknowledge).
Your handler acknowledges the effect after handling it.

For a first rollout in an existing app, see the [integration guide](doc/guides/integrating-actron.md).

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

## 2. Which kind of state machine do you need?

A **state machine** says which transitions are allowed. A **statechart** extends that idea
with hierarchy, parallel regions and history. Choose the smallest model that explains your
feature's behaviour. There are two application definition DSLs: `screenMachine` for
state-local screen rules with suspend entries, and `typedStateMachine` for explicit commands
and richer graph structure. Hierarchy and parallelism are declarations inside the latter,
not a runtime machine-type flag.

| Shape | Example | Actron representation |
|---|---|---|
| One state with changing data | A counter or an editable form | `screenMachine`, `on<Action>` and `target` |
| Flat, mutually exclusive phases | Idle → Loading → Content or Error | `screenMachine`; `on<Action> { target { ... } }` declares each graph edge |
| Timed work | Debounce a search query | `screenMachine` with `after` |
| Shared lifetime or nested phases | Sign-out leaves any connected chat | [Typed hierarchy and history](actron-statechart/README.md#typed-hierarchy-history-and-completion) |
| Simultaneous phases in one snapshot | Connection and upload progress | [Typed parallel regions](actron-statechart/README.md#typed-parallel-regions) |
| Work needs its own identity, queue policy or recovery | Durable message sends | [Explicit commands](actron-statechart/README.md#replay-ready-machine) |

The [workspace statechart walkthrough](actron-statechart/README.md#hierarchy-history-parallel-regions-timers)
shows why a session needs hierarchy: sign-out leaves both connection and chat, no matter
which chat is open. It uses the lower-level chart model to illustrate the graph.

Keep changing data such as queries and counters in state fields. Use distinct states when
allowed actions or work lifetimes change. Assign explicit node IDs in the state declarations
when checkpoints need stable IDs across class renames or code shrinking.

Declare a destination once, with an optional guard:

```kotlin
state<CitySearchState.Loading>(id = StateId("Loading")) {
    on<CitySearchAction.Found> {
        guard("search-found-revision", "Results belong to an older search") { action ->
            action.revision == state.revision
        }
        target { action -> CitySearchState.Success(state.query, state.revision, results = action.results) }
    }
}
```

The return type of `target` supplies the graph destination. Its value is the entire next state.
Only parallel regions bind an individual field through `readState` and `writeState`.
See the [transition guide](actron-statechart/README.md#declaring-a-transition-with-one-target-type)
and the complete [city search machine](examples/weather/shared/src/commonMain/kotlin/actron/example/weather/feature/cities/presentation/CitySearchMachine.kt).

### Several machines on one screen

Use parallel regions when independent phases belong to **one machine and snapshot**.
Use separate machines with `MachineGroup` when each feature owns its own state, actions and
commands. Typed routes translate an event from one member into an action for another.
Each machine keeps its own queue; the group does not make their state commits atomic.

The current [Weather composition](examples/weather/shared/src/commonMain/kotlin/actron/example/weather/app/assembly/WeatherMachines.kt)
uses a screen machine and three independent machines for current weather, hourly forecast
and advice. The screen emits refresh events; routes deliver each feature's refresh action.
The UI combines their snapshots without introducing another writable owner of feature state.
Use [typed invocation](actron-statechart/README.md#state-local-typed-invocation) when a parent
must own a child workflow in one atomic snapshot.


## 3. A Machine makes decisions; I/O runs afterward

A StateChart `Machine` defines behavior; `MachineStore` executes it and exposes `MachineSnapshot<C>`.

The decision engine takes a snapshot and an input and returns a `Decision`. Commands, timer
changes and effects are data in that decision. After commit, the Store runs the destination’s
entry block. Its result action goes through the same queue as a UI action.

The counter above can also run without coroutines:

```kotlin
val started = counterMachine.decide(
    counterMachine.initialSnapshot(CounterState()), MachineInput.Start(MachineTime.Zero),
)
val incremented = counterMachine.decide(
    started.snapshot, MachineInput.Dispatch(CounterAction.Increment, MachineTime.Zero),
)
// incremented.snapshot.context.count == 1; no Store or I/O was started.
```

`decide` does not execute suspend entry work. `MachineStore` runs that work and queues its
outcomes. Replay applies recorded outcomes without repeating I/O. It requires compatible
machine definitions/codecs and pure action rules; keep external reads and randomness out of
those rules. A graph describes declared structure; arbitrary guard predicates are not a proof that every edge is reachable.

The typed DSL supports [sealed phases](actron-statechart/README.md#state-types-shared-by-graph-ui-and-recordings),
[parallel regions](actron-statechart/README.md#typed-parallel-regions),
[hierarchy, history and completion](actron-statechart/README.md#typed-hierarchy-history-and-completion),
and [child invocation](actron-statechart/README.md#state-local-typed-invocation).
For tooling that assigns node IDs directly, use explicit-ID definitions.

## See the state behind the screen

The [Weather example](examples/weather/README.md) puts the application and Actron Inspector
side by side. Enable **Debug panel** in Settings before searching for **Rome, Italy**.

![Weather search results for Rome, Italy beside the event timeline and the Found action, showing State Before: Loading and State After: Success.](doc/assets/weather-inspector-event.png)

The application is on the left, the event timeline in the middle, and the selected decision
on the right. Inspect the action payload and before/after state, search or bookmark events,
and step through recorded snapshots. **Live** returns to the running application.

![Weather search graph with active state, timers and transition coverage.](doc/assets/weather-inspector-graph.png)

**Graph** shows the same machine definition used by the executor, including timers and
transition coverage. Pan, zoom, fit the diagram and select states or transitions for details.
The inspector is reusable through [actron-timetravel-compose](actron-timetravel-compose/README.md).

## 4. Inspect and share a recorded run

![Weather Inspector steps through state transitions and resumes execution from a saved checkpoint.](doc/assets/weather-time-travel.gif)

Viewing Weather history renders saved feature data without repeating network calls.
**Live** returns to the existing components. **Export** shares a recording; **Import** opens it
in view-only mode. Live history also supports **Continue from here**: `actron-decompose`
restores machine executors and Decompose navigation together. The application supplies definitions
and ordinary component factories, with no handwritten restoration coordinator.

The library's checkpoint and continuation APIs remain available for applications that need them.
See [Weather's recording and preview contract](examples/weather/README.md#session-history-and-replay).

```sh
./gradlew :weather:desktopApp:run
```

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

## Installation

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
