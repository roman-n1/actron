# How Weather uses Actron

[Back to the example](../README.md) · [Testing guide](../debugTools/src/commonTest/README.md)

Weather has two screens and five machine definitions. Read the search feature first; the weather
feature composes a screen parent with three independently executing child machines. Navigation is entirely Decompose's
responsibility. No third navigation machine is registered in Actron.

## Follow one input through the application

```mermaid
flowchart LR
    Screen[Compose screen] -->|UI intent| Component[Feature component]
    Component -->|dispatch action| Store[MachineStore queue]
    Store -->|current snapshot and input| Machine[Pure machine decision]
    Machine -->|new snapshot| Store
    Store -->|StateFlow / collectAsUiState| Screen
    Store -->|start Loading entry after commit| Entry[onEnter]
    Entry --> Repository[CitySearchRepository / HTTP]
    Repository -->|typed result action| Store
```

For search, the concrete chain is:

1. `CitySearchScreen` emits `CitySearchIntent.QueryChanged`.
2. The presentation mapper converts the intent to `CitySearchAction.ChangeQuery` and forwards
   it to the Store. It does not decide what state comes next.
3. `MachineStore` processes the input sequentially against its current snapshot. The machine
   returns updated data, state transitions and descriptions of commands/timers to execute.
4. The Loading entry calls `repository.search` and dispatches `Found` or `Failed` through the queue.
5. The component exposes `StateFlow<CitySearchUiState>`, projected from the Store by the
   presentation mapper. Compose renders that UI model without seeing `MachineSnapshot` or
   `CitySearchState`.

The factories take separate machine and UI contexts. Store callbacks run on the Store context;
components forward selection and Back on the UI context, which owns the Decompose stack. Suspending search runs in the entry coroutine;
reducers and guards must remain quick and deterministic. Configuring a different processor does
not make synchronous blocking work in a reducer appropriate. See the library's
[threading contract](../../../doc/guides/machine-mvi.md) for dispatcher and UI-collection details.

## Define a machine once

Start with [CitySearchMachine.kt](../shared/src/commonMain/kotlin/actron/example/weather/feature/cities/presentation/CitySearchMachine.kt).

| Declaration | Meaning in Weather |
| --- | --- |
| `CitySearchState` | Sealed screen state. Each variant carries the query and revision |
| `CitySearchAction` | User edits and typed operation results |
| `screenMachine` | Builds the search graph and its executable rules together |
| `state<T>` | Declares a graph node and its transitions |
| `on<Action> { guard; target }` | Declares one action edge; destination comes from target's return type |
| `always(transition = { ... })` | Chooses the next phase without another input |
| `after(delay = ..., transition = { ... })` | Declares an activation-owned debounce |
| `onEnter { ... }` | Calls the repository after commit and dispatches a typed result |

The machine context variant selects the graph node. `Success` carries the results and `Error`
carries the cause. The component maps those variants to `CitySearchUiState`; the screen renders
prepared messages, controls and result rows. Saved sessions and recordings serialize the sealed
machine state directly.
`MachineSnapshot` adds runtime configuration, revision and command/timer identities around the
context. The context's search `revision` identifies the query generation; it is distinct from
that runtime snapshot revision.

`DefinitionId` identifies a logical machine across its instances. `DefinitionVersion` is an
explicit compatibility contract for saved state/recordings. Bump it for incompatible behavioral
or data changes, including changes that do not alter the graph's visible structure. Region and
lane names are structural identifiers, not string keys for guards or effects.

### Search, cancellation and late answers

```text
Idle → ChangeQuery("Москва") → QueryChanged → always → Debouncing → after(350 ms) → Loading
Loading → ChangeQuery("Казань") → QueryChanged → always → Debouncing → after(350 ms) → Loading
Any search state → ChangeQuery(" ") → QueryChanged → always → Idle
```

`QueryChanged` tries the blank-query guard first, then an unconditional Debouncing fallback. The edit updates query/revision once.
The choice settles in the same decision: the history records both edges, and the UI receives
Idle or Debouncing. Each stable state declares its own `ChangeQuery → QueryChanged` edge.

The second edit updates the query/revision and exits the old `Loading` activation. Its entry coroutine
is cancelled immediately, before the next debounce expires. Further edits restart
the debounce. Clearing enters `Idle`, with no pending search and no displayed results.

The new `Loading.onEnter` calls the injected repository directly.
The HTTP client owns the request deadline. A repository failure enters the retryable Error state.
The entry rethrows cancellation so it reaches the suspended repository call. Retry is an action
without a query payload: only Error handles it, using the Store's committed query. If an edit
has already left Error, a queued Retry cannot replace that newer query.

Entry activation checks and the `Found`/`Failed` revision guards are an additional defense
for already queued results or callbacks outside the entry coroutine. A test that deliberately
injects an old result does not mean Weather intentionally leaves obsolete requests running.

### Four independent weather machines

[CityWeatherMachine.kt](../shared/src/commonMain/kotlin/actron/example/weather/feature/weather/presentation/CityWeatherMachine.kt)
owns the city header and accepts only `WeatherScreenAction.Refresh`. Its `WeatherScreenState` entry emits one
`WeatherScreenEvent.RefreshChildren`, both on fresh Start and on the Refresh self-loop.
It has no child action imports, repository calls or loading state.

[WeatherMachines.kt](../shared/src/commonMain/kotlin/actron/example/weather/app/assembly/WeatherMachines.kt)
is the retained composition owner. It creates four MachineStores, attaches them to a MachineGroup,
registers three typed routes, starts the children and then starts the parent. Children enter Ready
without commands or timers before their own routed Refresh starts loading:

| Definition | Own public inputs | Work |
| --- | --- | --- |
| `city-weather` | WeatherScreenAction.Refresh | Emits RefreshChildren |
| `current-weather` | CurrentWeatherAction.Refresh / Loaded / Failed | Calls WeatherRepository.load |
| `hourly-forecast` | HourlyForecastAction.Refresh / Retry / Loaded / Failed | Calls HourlyForecastRepository.load |
| `weather-advice` | WeatherAdviceAction.Refresh / Retry / Dismiss / Loaded / Failed | Loads weather and computes advice |

[CityWeatherMachine](../shared/src/commonMain/kotlin/actron/example/weather/feature/weather/presentation/CityWeatherMachine.kt)
keeps the typed routes next to the screen's actions, events and state transitions.
The three routes map the same parent event to three different action types. The children know
neither the screen nor one another. Current and Hourly each have Ready/Loading/Success/Error;
Refresh works from all four states. Hourly also accepts its own Retry from each state.
Advice has Ready/Loading/Hidden/Visible/Dismissed/Error; Refresh works from all six. Dismiss
from Loading, Visible or Error cancels only its own work. Retry from Error reloads only Advice.
Entry activation identities reject late answers; each machine also guards its selected city.

Advice calls the same WeatherRepository dependency as Current, but owns a separate request and
interprets the reading. Each global refresh makes two current-weather calls and one hourly call.
WMO precipitation codes follow [Open-Meteo](https://open-meteo.com/en/docs); wind >=40 km/h,
heat >=30°C and cold <=-10°C are demo thresholds. Labels and tips use native EN/RU XML resources.

A group route delivers `MachineInput.BridgeReceived` with the sender/effect MessageId. Each Store
has its own serialized queue, entries and timers: three deliveries are not one atomic decision.
`WeatherMachines` combines immutable snapshots into `WeatherContext`, a derived view rather
than another mutable owner. The component projects it into `CityWeatherUiState` before UI access.
Group deliveries remain independent decisions. The screen's combined StateFlow is a read-only
projection; it does not coordinate checkpoints or create another owner of live state.

## Components and lifetime

[WeatherRootComponent.kt](../shared/src/commonMain/kotlin/actron/example/weather/app/root/WeatherRootComponent.kt)
creates and renders the Decompose stack with `subscribeAsState()`. Each feature observes its
Store events for the component lifecycle and publishes navigation news through a typed bridge.
The root collects that news on the UI dispatcher and owns the stack.

[MachineInstance.kt](../../../actron-decompose/src/commonMain/kotlin/actron/decompose/MachineInstance.kt)
owns the Store and its coroutine scope, starts it after construction and closes/cancels it on
destruction. It has no knowledge of Weather, recording, profiling or restoration.
[WeatherComponentFactories.kt](../shared/src/commonMain/kotlin/actron/example/weather/app/assembly/WeatherComponentFactories.kt)
installs search with `sessionMachine`. The same definitions install the live Stores and
validate restored checkpoints; the debug root does not rebuild the graphs. The weather child
retains a `WeatherMachines` owner, which closes all four Stores when that child is popped.
Recording is supplied by
[WeatherMachineRecording](../debugTools/src/commonMain/kotlin/actron/example/weather/app/debug/WeatherMachineRecording.kt).
The adapters bind it before startup. The search child
stays on the back stack while weather is open; popping weather destroys that weather executor.
Ordinary Decompose hosts can retain Stores through their InstanceKeeper. Android release and
debug both use the saved-state session root, which creates new Stores from the saved checkpoint
before showing the restored route.

## Recording and preview

| Representation | Contains | Used for |
| --- | --- | --- |
| `MachineSnapshot<C>` | Context and runtime configuration/identities | Current state and pure decisions |
| `ExecutorCheckpoint<C, CMD>` | Executor snapshot and bookkeeping | Recording a machine's initial state and trace |
| `WeatherHistoryFrame` | Display state, active nodes, frozen coverage and optional session continuation | Preview and continuation |
| `WeatherRecordingFrame` | Serializable display state, active nodes and coverage | Imported view-only history |

[WeatherHistory.kt](../debugTools/src/commonMain/kotlin/actron/example/weather/app/debug/WeatherHistory.kt)
attaches `DecisionTraceObserver` before each store starts. `BoundedMachineRecorder` retains its
trace; `HistoryTimeline` bounds all instances to 500 events. The recording adapter derives an
immutable display projection from committed machine events. That projection never drives live
machines, components or navigation.

Selecting an event renders that feature's saved data without running commands. Returning to
**Live** shows the existing components. **Continue from here** uses `RestorableComponent` from
`actron-decompose` to replace the complete tree and resume all saved machine instances.
Ordinary `childStack` serializers provide navigation state; the app does not implement a restoration
coordinator. Each component installs its machine with `sessionMachine`; outside a restorable root
that helper behaves like `retainedMachine`.

### Android process recreation

`weatherSessionRoot` supplies a `savedStateKey`. The Activity's Decompose StateKeeper saves one
bounded checkpoint when Android saves the task. A fresh Activity restores the route, search and
weather Stores from that checkpoint. Completed reads are not repeated; pending reads can restart.
If the checkpoint is unsettled or oversized, only navigation is saved and the Stores load fresh.
The inspector's timeline is still in-memory and isn't part of the checkpoint.

[WeatherRecording.kt](../debugTools/src/commonMain/kotlin/actron/example/weather/app/debug/WeatherRecording.kt)
keeps the existing `actron.weather.display/3` schema and machine definitions. Import validates
schema, machine versions and graphs before displaying data. `HistoryRecordingPanel` has no
continuation controls. Platform `HistoryFiles` adapters open/save bytes. Import never creates a
feature component or HTTP command.

## Which Actron modules are involved?

| Module | Role here |
| --- | --- |
| `actron-statechart` | Machine DSL, decisions, queued Store, commands and timers |
| `actron-compose` | UI-safe collection of store snapshots |
| `actron-timetravel` | Recording, bounded history and display codecs |
| `actron-decompose` | Retained machine setup and component-bound observation |
| `actron-timetravel-compose` | Reusable history/graph inspector and resizing |
| `actron-test` | Scripted executor tests, graph exploration, coverage and test-trace export |

Weather intentionally demonstrates debug tooling on every target. In a production app, isolate
debug modules in debug/test dependencies. The reusable library owns machine behavior; the host
owns navigation, lifecycle adapters, display projections and platform file access.


## Component boundaries

Weather uses Decompose for component lifetime and navigation, factories for wiring, and Compose
for rendering immutable UI models and sending intents. Actron Stores own feature state.

Components communicate through bridges, not callbacks. Each child gets only its publishing
endpoint, and the parent observes its news. `MachineGroup` is separate: it routes events between
Stores without giving the root control of their state.

## One-call machine installation

`actron-decompose` provides the machine installation API:

```kotlin
val store = componentContext.retainedMachine(
    key = "city-search",
    machine = CitySearchMachine.create(repository),
    initial = CitySearchState.Idle(),
    coroutineContext = machineContext,
)
```

No explicit scope, `getOrCreate`, `start` or close callback is needed. The default processor
is `Dispatchers.Main`; supply `coroutineContext` for a different owning dispatcher or tests.
A stable key identifies a Store for the lifetime of that `InstanceKeeper`. Recreating a component
with that key returns the original Store and does not replace its dependencies. Distinct business
instances require distinct keys (or, as in Weather, distinct child keepers).

Search optionally adds recording to that same retained-machine call:

```kotlin
recording = history.recording()
```

The weather factory receives `recordings = history::weatherRecordings`, creating one diagnostic
projection per weather component. Observers attach before startup, so the first decision is
recorded. Recreating a host with the same keeper does not bind another recorder.
Handlers must not retain a component, bridge endpoint or UI-lifecycle scope.

Weather starts its children before its screen parent. A fresh parent emits RefreshChildren on
entry. Reusing the same keeper preserves completed regions and does not start them again.
Destroying the keeper closes the stores and cancels their entries.

A single `actron-decompose` module exposes the standard machine/Store integration. It depends
on core/statechart and Decompose, and has no time-travel, persistence-codec or Compose dependency.

## Declared screen transitions

Search uses `screenMachine` with `guard / target` declarations. Its edges
include actions, two automatic choices and one debounce timer. The graph is available before
execution, and decision explanations use named guards to report why old results are rejected.
`target` infers the destination type from its factory. A query edit or retry advances the
revision. Result transitions carry the current query and revision into the next state.

This changes search continuation from v12: debounce retains its remaining delay,
and QueryChanged settles within the edit decision instead of publishing a separate entry result.
Version 18 added the Retry edge. Version 19 uses explicit state IDs matching the previous
inferred IDs and names the response guards. Android rejects a complete task checkpoint from
an older search definition and starts from the initial route. A task saved as navigation-only
still restores its route and starts with fresh Stores.
HTTP remains restartable read work, not a saved coroutine stack. `CitySearchGraphTest` verifies
restoration, graph edges and both outcomes of response guards.

The weather screen and its three feature machines also use `screenMachine`. Each Loading entry
calls its repository and dispatches Loaded or Failed. A restored Loading entry starts a fresh repository call. The parent’s entry emits RefreshChildren.

Display recordings validate machine definition versions and graphs before preview. Android task
checkpoints follow the separate [process recreation contract](#android-process-recreation).

## Presentation boundaries

Both feature components expose UI models: `CitySearchComponent.state` contains
`CitySearchUiState`, and `CityWeatherComponent.state` contains `CityWeatherUiState`.
Their read-only StateFlow projections read current sources for `value`/`replayCache`,
map subscriptions and suppress equal UI models. They introduce no writable state or
sharing scope; cancelling a UI collector releases its subscriptions without closing a
retained machine.

The weather projection covers the screen parent and all three child machines: current
weather, hourly forecast and advice. `WeatherContext`, machine phases, revisions and
technical failures remain behind the component boundary. Forecast cards receive prepared
text; the mapper parses update timestamps, and Compose resolves locale-dependent resources.
Screen intents are mapped back to the owning machine or to navigation news; components
only execute the mapped commands. Debug previews use the same mappers with read-only
controls. Recording stores immutable display data; it never becomes an owner of live state.
