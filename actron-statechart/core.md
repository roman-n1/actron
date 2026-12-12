# Store runtime contracts

The execution engine beneath Actron's StateChart machines. Applications create a
[`MachineStore`](../actron-statechart/README.md) or use
[`retainedMachine`](../actron-decompose/README.md) for Decompose components.

The standalone `Store(...)` construction DSL has been removed. `StoreBuilder` and
`createRuntimeStore` are internal module infrastructure guarded by `InternalActronApi`.
There is no supported handwritten reducer replacement. Compatibility aliases are not provided.

## Public runtime contracts

`Store` remains the read/dispatch/lifetime contract implemented by `MachineStore`. Compose,
plugins and test helpers share it without introducing another state writer. `Action`, `Event`,
observation handles, execution policies and failure handlers support the machine runtime.

Create one machine per owner, dispatch typed actions, observe immutable snapshots, and close
it when the owner ends. `closeAndJoin()` also waits for cancellation cleanup. Lifecycle-bound
observation belongs to the current component; it does not own a retained machine's lifetime.

A machine decision is the sole writer of a snapshot. A screen machine runs suspending work in
`onEnter` and dispatches typed result actions. A machine with explicit commands describes them
in pure hooks. The command handler runs them and sends their results back through the queue.

## Runtime reference

The [Store runtime reference](../doc/guides/store-api.md) covers migration, startup,
observation, configuration and shutdown. Applications start with the
[typed counter](../README.md#1-a-store-for-a-counter) or the
[Weather example](../examples/weather/README.md).

See the [StateChart-only API decision](../doc/internal/adr/2026-10-25-statechart-only-api.md).
