# Actron

![Actron — actions and states turn tangled behavior into an ordered graph.](doc/assets/actron-chaos-to-order.png)

**Kotlin Multiplatform MVI with typed state machines.**

[![Maven Central version](https://img.shields.io/maven-central/v/io.github.roman-n1/actron-statechart)](https://central.sonatype.com/artifact/io.github.roman-n1/actron-statechart)

Describe states, actions and transitions in Kotlin. Actron processes actions in order,
publishes state, and runs suspending entry work such as network requests. The same machine definition
supports diagrams, tests, recordings and replay.

A screen has three parts:

| Part | Responsibility |
|---|---|
| `screenMachine` | Declares the screen states, allowed transitions and cancellable entry work |
| `MachineStore` | Queued execution, observable snapshots and command/timer lifetimes |
| Screen | Sends actions and renders the state published by the Store |

The UI sends actions and reads `snapshot.context`. Only machine decisions change state.
An entry calls its repository and sends the result back with `dispatch`.

[Start with `screenMachine`](#1-a-store-for-a-counter) · [Debounced search](#requests-and-results) ·
[Installation](#installation) · [Weather demo](#see-the-state-behind-the-screen) ·
[Agent skills](#skills-for-your-ai) · [Modules](#modules)

Actron is useful when cancellation, retries, timers or concurrent workflows are part of the
feature's behavior. A counter can use one state; a loading screen can use sealed phases;
more complex workflows can add hierarchy or parallelism. Navigation, repositories and DI
remain application concerns.

**Total Null Safe by design.** Actron's domain values and API contracts are non-null.
Lifecycle phases and domain outcomes model absence explicitly. Source and compiler checks
enforce this policy across the library, examples, tests and tooling in CI. Nullable platform
and dependency APIs are normalized at their boundaries; see the
[null-free API and enforcement policy](doc/guides/absence-policy.md) for the exact scope.

## 1. A Store for a counter

`screenMachine` declares transitions inside each state. Read the immutable `state` and
propose its replacement with `target`. No separate node IDs or reducer registration
strings are needed.

<!-- compiled-quick-start -->
```kotlin
import actron.core.Action
import actron.statechart.machine.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers

data class CounterState(val count: Int = 0)
sealed interface CounterAction : Action {
    data object Increment : CounterAction
    data object Decrement : CounterAction
}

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

fun counterStore(scope: CoroutineScope) = MachineStore(
    machine = counterMachine,
    context = CounterState(),
    scope = scope,
    coroutineContext = Dispatchers.Default,
)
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

The Store engine has no public construction DSL. For retained components, use
[`retainedMachine`](actron-decompose/README.md).

## Platform support

The state-machine runtime is independent of the UI framework. See the
[Kotlin target matrix](doc/guides/platform-support.md) for headless modules, adapters,
file-backed journals, and what CI builds or runs on each target.

## Requests and results

Use the same `screenMachine` for a real screen. In [Weather's city search](examples/weather/shared/src/commonMain/kotlin/actron/example/weather/feature/cities/presentation/CitySearchMachine.kt),
a nonblank edit enters `Debouncing`. The timer belongs to that state, not to the UI:

```kotlin
state<CitySearchState.Debouncing> {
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
the machine; the entry sends the result back as an action:

```kotlin
onEnter {
    val result = runCatching {
        CitySearchAction.Found(state.revision, repository.search(state.query.trim()))
    }.getOrElse { error ->
        if (error is CancellationException || error !is Exception) throw error
        CitySearchAction.Failed(state.revision, "Could not load cities. Try again.")
    }
    dispatch(result)
}
```

The `Loading` state also declares `ChangeQuery` locally. Leaving it cancels the old request, and
the Store ignores a result from an entry that is no longer active. The entry propagates
cancellation instead of reporting it as a failed request. Keep guards and targets synchronous;
use `onEnter` for suspending work. On restore, a pending entry restarts with its saved state.

Sometimes the action should restart the current state without changing its data. In the
[Weather screen machine](examples/weather/shared/src/commonMain/kotlin/actron/example/weather/feature/weather/presentation/CityWeatherMachine.kt),
`on<WeatherScreenAction.Refresh> { reenter() }` exits and re-enters the same state, so
`onEnter` emits a fresh request to update the child machines. Use `onEvent` instead when an
action should emit an event without restarting the state. A screen with no events can use
`Nothing`. See the [request and threading contract](doc/guides/machine-mvi.md).

`reenter()` is not available in `1.0.0-beta.2`. In this one-state example, use
`on<WeatherScreenAction.Refresh> { target { state } }` on that release, or use a
[local Actron checkout](#installation) to try `reenter()`.

Use `store.event` for transient events. If the UI must still handle an effect after recreation
while the Store stays alive, opt into retention and use
[`CollectPendingEffects(store.pendingEffects)`](actron-statechart-compose/README.md#collect-and-acknowledge).
Your handler acknowledges the effect after handling it. The linked guide covers older versions.

For a first rollout in an existing app, see the [integration guide](doc/guides/integrating-actron.md).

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
feature's behaviour.

| Shape | Example | Actron representation |
|---|---|---|
| One state with changing data | A counter or an editable form | `screenMachine`, `on<Action>` and `target` |
| Flat, mutually exclusive phases | Idle → Loading → Content or Error | `screenMachine`; `on<Action> { target { ... } }` declares each graph edge |
| Timed work | Debounce a search query | `screenMachine` with `after` |
| Shared lifetime or nested phases | Sign-out leaves any connected chat | [Typed hierarchy and history](actron-statechart/README.md#typed-hierarchy-history-and-completion) |
| Simultaneous phases in one snapshot | Connection and upload progress | [Typed parallel regions](actron-statechart/README.md#typed-parallel-regions) |
| Work needs its own identity, queue policy or recovery | Durable message sends | [Explicit commands](actron-statechart/README.md#replay-ready-machine) |

The [messenger statechart walkthrough](actron-statechart/README.md#hierarchy-history-parallel-regions-timers)
shows why a session needs hierarchy: sign-out leaves both connection and chat, no matter
which chat is open. It uses the lower-level chart model to illustrate the graph.

Keep changing data such as queries and counters in state fields. Use distinct states when
allowed actions or work lifetimes change. The typed DSL derives graph IDs from state types;
there is no separate phase-to-ID map.

Declare a destination once, with an optional guard:

```kotlin
state<CitySearchState.Loading> {
    on<CitySearchAction.Found> {
        guard { action -> action.revision == state.revision }
        target { action -> CitySearchState.Success(state.query, state.revision, action.results) }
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
those rules. A behavior graph is a conservative envelope, not proof that every edge is reachable.

The typed DSL supports [sealed phases](actron-statechart/README.md#state-types-shared-by-graph-ui-and-recordings),
[parallel regions](actron-statechart/README.md#typed-parallel-regions),
[hierarchy, history and completion](actron-statechart/README.md#typed-hierarchy-history-and-completion),
and [child invocation](actron-statechart/README.md#state-local-typed-invocation).
Explicit-ID definitions remain available for lower-level tools and existing users.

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

Viewing Weather history renders saved feature data without repeating network calls.
**Live** returns to the existing components. **Export** shares a recording; **Import** opens it
in view-only mode. Live history also supports **Continue from here**: `actron-decompose-session`
restores machine executors and Decompose navigation together. The application supplies definitions
and ordinary component factories, with no handwritten restoration coordinator.

The library's checkpoint and continuation APIs remain available for applications that need them.
See [Weather's recording and preview contract](examples/weather/README.md#session-history-and-replay).

```sh
./gradlew :weather:desktopApp:run
```

## Skills for your AI

Start agents with [skills/README.md](skills/README.md). The repository provides three focused
skills: [modeling and integration](skills/actron-model/SKILL.md),
[testing](skills/actron-test/SKILL.md), and [inspection/replay](skills/actron-inspect/SKILL.md).
Ask the agent to read the relevant `SKILL.md`; installation is optional.

For work inside this repository, read [AGENTS.md](AGENTS.md) first. For application code,
verify the resolved Actron version and use its matching signatures and examples.
`StoreBuilder` and `createRuntimeStore` are internal; application reducers use the StateChart
`Machine`. The former standalone Store DSL is unsupported.

## Installation

Add `mavenCentral()` to your Gradle dependency repositories. Set `actronVersion` to the
version shown in the Maven Central badge above. For Kotlin Multiplatform, add the modules
you need to `commonMain`.

```kotlin
// Kotlin Multiplatform build.gradle.kts in your application
val actronVersion = "VERSION_FROM_MAVEN_CENTRAL"

kotlin {
    sourceSets {
        commonMain.dependencies {
            implementation("io.github.roman-n1:actron-statechart:$actronVersion")
            // For Decompose: implementation("io.github.roman-n1:actron-decompose:$actronVersion")
        }
    }
}
```

For an Android-only build, the same dependency line belongs in `dependencies { … }`.
Use a single version for the Actron modules in your build.

The `1.0.0-beta.2` release contains `actron-core`, `actron-observability`,
`actron-statechart`, `actron-decompose`, `actron-compose`, `actron-persistence` and
`actron-bom`. The other modules are available in the complete `1.0.0-beta.1` release
and from a source checkout.

To develop against a local Actron checkout, add `includeBuild("../actron")` to your
application's `settings.gradle.kts`. Gradle substitutes the local projects for the
matching Maven coordinates.

## Modules

Every library module has its own README with setup, examples and its contract.

| Module | Purpose |
|---|---|
| [actron-core](actron-core/README.md) | Internal execution engine and shared action/event/lifetime contracts |
| [actron-decompose](actron-decompose/README.md) | One-call retained machine setup and lifecycle-bound observation for Decompose |
| [actron-decompose-session](actron-decompose-session/README.md) | Optional restoration of Decompose trees and machine checkpoints |
| [actron-compose](actron-compose/README.md) | `ViewStore`, state rendering, derived UI values and transient event collection |
| [actron-message](actron-message/README.md) | Transient messages from command handlers and runtime subscriptions |
| [actron-logging](actron-logging/README.md) | Store logging and structured journal output |
| [actron-test](actron-test/README.md) | Await processing, record states/events and diagnose handlers |
| [actron-statechart](actron-statechart/README.md) | Declarative model, validation, diagrams, chart runtime and pure Machines |
| [actron-statechart-compose](actron-statechart-compose/README.md) | Collect pending effects in Compose |
| [actron-statechart-test](actron-statechart-test/README.md) | Scripted/generated scenarios, data and rules DSL, virtual time and coverage |
| [actron-timetravel-test](actron-timetravel-test/README.md) | Optional export of generated test traces as view-only recordings |
| [actron-diagnostics](actron-diagnostics/README.md) | KMP causal traces for decisions, commands, timers and bridge effects |
| [actron-diagnostics-sdk](actron-diagnostics-sdk/README.md) | Optional OpenTelemetry and Sentry adapters for JVM/Android |
| [actron-diagnostics-crashlytics](actron-diagnostics-crashlytics/README.md) | Optional Android Crashlytics adapter |
| [actron-observability](actron-observability/README.md) | Ordered, bounded diagnostic journal and file storage |
| [actron-persistence](actron-persistence/README.md) | Current checkpoint codecs and restoration without debug tooling |
| [actron-timetravel](actron-timetravel/README.md) | Recording, codecs, checkpoints, replay and isolated branches |
| [actron-timetravel-compose](actron-timetravel-compose/README.md) | Inspector UI and group replay/experiment controls |
| [weather](examples/weather/README.md) | Compose Multiplatform MVI weather app with a live API and resizable debug panel; not a published library |

## Project and compatibility

Actron is the independent [roman-n1/actron](https://github.com/roman-n1/actron) fork of
[koma-kt/koma](https://github.com/koma-kt/koma) 4.0.0. Artifacts use `io.github.roman-n1`
and packages use `actron.*`. Existing Koma consumers must migrate and recompile;
source, binary and runtime interoperability with upstream Koma is unsupported.

See [migration from Koma](doc/guides/migrating-from-koma.md), the
[divergence inventory](doc/internal/design/2026-09-28-statechart-roadmap.md#divergence-inventory-vs-upstream-400),
and the [unreleased API baseline](doc/internal/adr/2026-10-26-unreleased-api-baseline.md).
Library and example sources follow the [absence policy](doc/guides/absence-policy.md).

## Contributing and deeper reading

- [Kotlin code style](doc/guides/code-style.md): `./gradlew ktlintCheck` to verify, `./scripts/format-kotlin.sh` to format the entire repository.

- [Machine MVI guide](doc/guides/machine-mvi.md): decisions, commands, lifetime and execution policies.
- [Absence policy](doc/guides/absence-policy.md): migration away from null and optional containers, API changes and the CI guard.
- [Device resource budgets](verification/resource-soak/README.md): required Android/iOS soak runs, resource cleanup, memory plateau and commit latency reports.
- [Internal documentation](doc/internal/README.md): architecture, decisions, review evidence and roadmap.
- [IntelliJ plugin](tooling/intellij-plugin/README.md): K2 gutter, model Find Usages and diagram navigation.
- [Build conventions](build-logic/README.md): Maven Central release setup, BOM version alignment and CI cost controls.
- Validation: `./gradlew jvmTest apiCheck checkDebugGraph`; the CI also tests Android, iOS, JS and Wasm.
- Published artifacts: `scripts/verify-published-consumer.sh jvm` builds an
  [independent Maven consumer](verification/published-consumer/README.md); CI also compiles its
  Android, JS, Wasm and iOS variants.

Published-consumer checks reject upstream Koma dependencies in Actron's dependency graphs.

The [MVI architecture audit](doc/architecture/api-audit.md) records API decisions, measured Weather changes
and the [migration path](doc/architecture/migration-guide.md).
