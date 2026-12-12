# Store runtime reference

Define screen behavior with [`screenMachine`](../../README.md#1-a-store-for-a-counter)
and run it with `MachineStore`. The Store publishes `MachineSnapshot<C>`. Read
`snapshot.context` for the domain state and send typed actions with `dispatch`.
The [MVI guide](machine-mvi.md) covers decisions, repository calls and dispatchers.

If you are migrating a standalone Store definition, translate its behavior at the
machine boundary:

| Older Store DSL | StateChart API |
|---|---|
| `Store(initialState) { ... }` | Declare a `screenMachine` and construct a `MachineStore` with its initial context. Use [`retainedMachine`](../../actron-decompose/README.md) with Decompose. |
| `state<S> { action<A> { nextState { ... } } }` | Declare `state<S> { on<A> { target { ... } } }`. Add a `guard` when the transition is conditional. |
| `enter` or launched repository work | Run suspending work in `onEnter` and dispatch typed result actions. Use [explicit commands](../../actron-statechart/README.md#replay-ready-machine) when work needs lane policies or command recovery. |
| `recover` for expected request errors | Map the error to a failure action and declare its transition. Propagate cancellation. Configure the runtime's `exceptionHandler` for unexpected failures. |
| Debounced action handler | Declare `after` on a waiting state. Exiting that state cancels its timer. |
| An action that only emits an event | Declare `onEvent<Action> { state, action -> ... }` to emit a typed event while preserving the activation. |

`Store` is the shared observation, dispatch and lifetime interface. `StoreBuilder`
and `createRuntimeStore` are internal engine APIs. See the
[StateChart-only API decision](../internal/adr/2026-10-25-statechart-only-api.md).

## Cancellable observation and shutdown

`state` is a conflated flow of committed snapshots. `currentState` reads the
latest snapshot. Both `state` collection and `observeState` can start the Store
under the default `AutoStartPolicy.OnDispatchOrStateCollection`. With
`AutoStartPolicy.OnDispatch`, use `dispatch` or an explicit `start()`.

`observeState` and `observeEvent` are members of `Store`. Their callbacks run in
the Store's execution context. For native UI, switch to the platform's UI context
before rendering. State registration is asynchronous. Event observation is
registered before the call returns, so it can observe subsequent startup events.
Reading `currentState` or observing `event` alone leaves a passive Store idle.
Transient events are delivered to active subscribers.

Close an observation handle to cancel that observer. An executing callback may
finish after the handle closes. Close the Store when its owner ends. If a
replacement must wait for cleanup, call `closeAndJoin()` from a surviving scope.
An owned callback or coroutine can request `close()` directly. The full contract
is in [`Store.kt`](../../actron-statechart/src/commonMain/kotlin/actron/core/Store.kt).

## Runtime configuration

Pass runtime settings when creating the Store. `coroutineContext` selects
decision processing and `scope` supplies the execution context and parent
lifetime for entry work, timers and commands. An admission policy bounds incoming
actions when needed. The configuration block exposes startup and plugin policies,
an exception handler, and an optional `StateSaver<MachineSnapshot<C>>`.

Register a `Plugin<MachineSnapshot<C>, A, E>` with
[`MachineConfiguration.plugin`](../../actron-statechart/src/commonMain/kotlin/actron/statechart/machine/MachineConfiguration.kt).
The plugin observes committed snapshots and events. Its dispatched actions enter
the normal queue. See the [threading and runtime guide](machine-mvi.md#processing-and-ui-threads)
and the [logging plugin example](../../actron-statechart/logging.md).

Use [machine persistence](../../actron-persistence/README.md) to encode checkpoints
with their execution state. For an Android ViewModel or a retained Decompose
component, use the matching adapter described there.

## Compose

Use [`rememberViewStore` or `collectAsUiState`](../../actron-compose/README.md)
to render the current snapshot and dispatch actions. Keep the Store with its owner.
Use [pending effects](../../actron-compose/pending-effects.md) for effects that
must remain available across composition recreation while the Store stays alive.

## Testing Store

Use the [`actron-test` counter example](../../actron-test/README.md#test-the-counter)
to dispatch an action and assert the committed domain state. Use
[Machine scenarios and the executor test driver](../../actron-test/statechart-testing.md)
to test timers, command lifetimes, outputs and generated paths.
