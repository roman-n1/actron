# MVI with MachineStore

`MachineStore` is the runtime for MVI screens. Define behavior with
[`screenMachine`](../../README.md#1-a-store-for-a-counter) using `state`, `on`, `guard`
and `target`. The runtime serializes inputs, commits snapshots, executes work and feeds results
back to the same queue. Reducers use Actron's own StateChart implementation. The low-level Store
engine is internal; applications cannot install competing handwritten reducers.

## UI boundary

```text
UI event → UI action mapper → domain Action → Machine → domain State → state mapper → UI state
                                               ↓
                                      committed domain Event → navigation / parent
```

Use `store.present(stateMapper, actionMapper)` from `actron-statechart`. It exposes only
`state: StateFlow<UiState>` and `onUiEvent(UiEvent)`. `UiActionMapper` receives the UI event,
current domain context and a dispatch callback; it can validate/convert UI payloads and emit no
action for obsolete selections. The machine never needs a UI type. Keep both mappers pure.
If a business decision depends on the state when the action is **processed**, express it in
the machine, not in a mapper reading an earlier snapshot. Weather sends Retry without a query;
the Error state decides whether to retry and which query to use.
`projectState` and `combineStates` expose derived StateFlows without another mutable state owner.

`screenMachine` supports `onEvent<DomainAction> { state, action -> DomainEvent(...) }` at the
root or in a state. It emits an output after commit without re-entering the state or restarting
its entry request. A state-local transition takes precedence over a root output handler.

Consume transient events with `store.event`. For a UI effect that should wait for a new
collector while the Store stays alive, opt into a retained policy and consume
`store.pendingEffects`, or use
[`CollectPendingEffects`](../../actron-compose/pending-effects.md#collect-and-acknowledge)
in Compose. Acknowledge only after handling; redelivery is possible. This is not a
process-death or exactly-once guarantee.

For cross-screen time travel, use [Decompose session restoration](../../actron-decompose/session.md).
Machine serialization cannot infer navigation or reverse server mutations: routing must participate
through Decompose's serializers and resumed commands must be safe to restart.

## Optional navigation and DI hosts

The host may be a ViewModel, a Decompose component, or an independently chosen navigation
or DI framework. Keep the machine as the only writer of its state; use `projectState` and
`combineStates` for display values. Equal projected current values are conflated, but
transient events are not state: observe them separately. A collector owns its own subscription;
ending a collector does not end the Store, and direct `StateFlow.value` derives the latest
committed values without a hidden collection scope. Combining independent stores is not an
atomic multi-machine transaction.

- **Jetpack AppState:** StateStore and Transform are alpha as of this evaluation. Do not copy
  a machine's writable state into another state store to integrate a UI. Reach for Actron's
  existing read-only projections first; consider an app-owned one-way snapshot-derived
  projection only when a real use case benefits from it. Keep effects separate.
- **Voyager:** an application-owned `ScreenModel` can create the Store in its own lifetime
  and close it on disposal. Use a distinct stable entry key/tag for each occurrence of a
  screen. Navigation restoration of screen arguments is not restoration of the Store's
  snapshot. Test same-screen instances, recreation and removing only the intended entry.
- **Koin:** inject repositories and factories into the app's existing entry owner (for
  example an Android ViewModel); do not register an entry-bound Store as a global singleton.
  Stable entry identity and the owner's lifetime determine which instance survives, not
  repeated injection calls or new runtime parameters. Use the existing saved-state contract
  where applicable.

These are integration boundaries, not shipped AppState/Voyager/Koin adapters or tested
third-party runtime recipes. Add a dedicated module only after a concrete consumer shows
fewer ownership errors or materially less boilerplate, with lifecycle, restoration and
ordinary core-consumer checks. See [the evaluation](../internal/design/2026-10-06-competitive-roadmap.md#p5-assessment--2026-12-28).

## One writer, one ordered input stream

```text
UI / external producer ── action ──┐
entry coroutine ── result action ──┼─ queue → Machine.decide(current snapshot, input)
timer ── timer input ──────────────┘                         │
                                                one snapshot commit
                                                   │             │
                                             StateFlow/UI    entries/timers
```

- Inputs are decided sequentially in acceptance order **within one machine**. Concurrent
  callers have no universal wall-clock order; acceptance establishes it. Accepted inputs can
  still be discarded when the store closes. Admission policies can refuse new inputs.
- Only the machine decision commits the next snapshot. Configuration does not expose
  arbitrary state handlers, reducers, or recovery that can replace that snapshot.
- State-local DSL handlers are branches of the same pure decision, not independent writers.
  Keep context immutable (including nested collections); the runtime cannot prevent mutation
  through an application-owned mutable reference. Keep guards and targets pure. Use suspend `onEnter` for repository calls.
- Commands execute after commit, outside the processing lock. They may run concurrently;
  their result actions are processed sequentially against the then-current snapshot.
- Activation/command identities reject results from commands no longer registered, including
  responses arriving after exit. Lane policies control replacement, queuing and concurrency.
- `resumeMachineStore` creates a new runtime from a checkpoint. It is not a state setter on a
  running store. Close the old store when replacing it; resume requires explicit checkpoint recovery and running
  requests may execute again. Use restartable handlers.

## Processing and UI threads

Choose execution policy when creating the runtime; keep dispatcher objects out of the pure
machine definition, which can be replayed without coroutines:

```kotlin
val store = MachineStore(
    machine = CitySearchMachine.create(repository),
    context = CitySearchState.Idle(),
    scope = entryScope,
    coroutineContext = Dispatchers.Default,
)
```

`coroutineContext` controls decisions and snapshot commits. `scope` controls entry and command execution,
timers and event delivery, and supplies their parent lifetime. They are separate contexts.
Cancelling the execution scope closes admission and shuts down the Store rather than accepting
inputs for an executor that has ended. Already accepted inputs may be discarded; call
`closeAndJoin()` when the owner must also wait for command cleanup.
Pass a scope with the desired command dispatcher; suspending network calls need not block
Main, but blocking repositories must switch to a suitable dispatcher themselves.

| Processing dispatcher | Sequential decisions | Same physical thread |
|---|---|---|
| `Dispatchers.Main` | Yes | Platform UI thread |
| Dedicated single-thread dispatcher (JVM) | Yes | That thread; the owner must close it |
| `Dispatchers.Default` / `Dispatchers.IO` (where available) | Yes | No: a pool may select different threads |

The default processing context is `Dispatchers.Default`; choose Main explicitly for UI-thread
processing. Do not use Unconfined for thread confinement. Each machine has its own queue;
two machines sharing a thread do not acquire a shared global history order automatically.

For Compose, use the independent UI adapter from `actron-compose`:

```kotlin
import actron.compose.collectAsUiState
import androidx.compose.runtime.getValue

// Inside a composable, on the platform UI thread:
val snapshot by store.state.collectAsUiState()
```

This collects on `Dispatchers.Main.immediate` and updates Compose state there regardless of
the producer's dispatcher. Collection is cancelled with the composition. It does not move
a wrongly created background composition to Main. The host must supply Main (for example
`kotlinx-coroutines-swing` on Desktop). Plain `Store.observeState` callbacks run in the store
context and must not mutate UI directly from a background processor. For non-Compose UI,
collect `store.state` in a UI-owned Main scope.

`StateFlow` conflates equal/rapid states; rendering is not an audit log. Use decision observers
or the bounded recorder to capture every decision, independently of UI collection.

## Runtime configuration

`MachineStore(...) { ... }` exposes `MachineConfiguration<C, A, E>`. Plugins use the feature's
`A` action type; dispatch from a plugin enters the same admission queue as dispatch from UI.
Scheduler inputs, command completion and timer bookkeeping remain inside the executor.
Plugins observe committed snapshots and machine effects; they cannot install another reducer.

Use explicit application bridges for component communication. When Store-to-Store messages
must be recorded and replayed, declare [`MachineGroup` routes](../../actron-statechart/README.md#running-a-machine)
between the participating Stores.

Snapshot persistence, failure handlers and execution policies remain independent runtime options.

## Repository calls and command handlers

Weather injects each repository into its screen machine. The Loading entry calls the
repository, maps its result to an action and dispatches it. The Store cancels that entry on exit.
See the [current weather machine](../../examples/weather/shared/src/commonMain/kotlin/actron/example/weather/feature/currentweather/presentation/CurrentWeatherMachine.kt).

For machines that explicitly model commands, `commandHandler` maps one command type and
`commandHandlers` registers multiple types.

Exactly one handler must match a command. Missing/overlapping registrations fail before
executing the request; the scheduler reports this as a command failure. Routing is checked at
execution time, not compile-time exhaustiveness. `onFailure` explicitly maps service exceptions
into domain actions; cancellation is rethrown, never rendered as an error. Unexpected exceptions
not mapped by the application can be rethrown for the runtime exception handler.

For subscriptions with multiple results, retain `CommandHandler { envelope, results -> ... }`.
It also cannot write store state. Timers, lane policies, checkpoint identities and history
work identically with both handler APIs.

See the [actual search machine](../../examples/weather/shared/src/commonMain/kotlin/actron/example/weather/feature/cities/presentation/CitySearchMachine.kt)
and [Weather machine composition](../../examples/weather/shared/src/commonMain/kotlin/actron/example/weather/app/assembly/WeatherMachines.kt).
