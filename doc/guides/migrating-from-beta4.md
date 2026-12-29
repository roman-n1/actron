# Upgrading from Actron 1.0.0-beta.4

The checkout consolidates the application definition DSLs into `screenMachine` and
`typedStateMachine`. If your application or a precompiled dependency uses the removed
factory functions or their Behavior DSL builder types, migrate that code and recompile it.
There are no compatibility aliases for those removed declarations.

| beta.4 declaration | Replacement |
|---|---|
| `stateMachine(id, version, initial = nodeId) { ... }` | `typedStateMachine(id, version, initialId = nodeId) { ... }` |
| `parallelStateMachine(id, version) { region(...) { ... } }` | `typedStateMachine(id, version) { region(...) { ... } }` (no root initial argument) |
| `behaviorStateMachine(id, version, initial = value) { ... }` or its `initialType` overload | Declare screen transitions with `screenMachine`, or use `typedStateMachine(initial = ...)` for explicit commands or advanced structure. This requires reviewing each rule, not just renaming the function. |

The explicit-ID and root-region forms keep the same builders. The typed-value form
uses the named `initial` argument. See [choosing the definition DSL](../../actron-statechart/README.md#choosing-the-definition-dsl)
and the [parallel example](../../actron-statechart/README.md#typed-parallel-regions).
A simple screen may define its rules directly in the new `MachineStore` convenience factory;
keep a reusable definition with `screenMachine` when you need decision tests, recording,
or retention.

## Migrating Behavior DSL rules

1. List each source state, input, guard and target. Declare the actual destination
   instead of letting an arbitrary Kotlin handler select it at runtime. Split multiple
   alternatives into guarded rules in their original precedence order.
2. Preserve state-local rules that formerly consumed an action before its shared fallback,
   even when the local rule did not change state. Rewrite shared rules explicitly where needed;
   do not turn them into additional listeners or confuse events with state transitions.
3. Preserve internal versus external transitions. In particular, a same-type replacement
   does not necessarily mean re-entering the state; re-entry restarts its owned work and timers.
4. Move asynchronous entry results into typed actions. The owning activation's `onEnter`
   dispatches the result, and a declared transition handles it against the current state.
   Use explicit commands and concurrency policies when the workflow needs command identity.
   Do not copy the captured entry snapshot back over newer state.
5. Verify the migrated definition using [machine tests](../../actron-test/statechart-testing.md):
   successful and refused inputs, stale results, cancellation, retained effects, and recovery.
   Preserve stable IDs when compatible. Bump the definition version when the graph or payload
   contract changes, and provide and test a migration for recordings you need to keep.

For help finding the machine in existing ViewModels or Decompose components, see
[actron-migrate](../../skills/actron-migrate/SKILL.md) and the [state cookbook](state-cookbook.md).

## Compatibility evidence and limits

The [frozen JVM consumer rehearsal](../../verification/jvm-binary-upgrade/README.md)
runs already compiled beta.4 code against a staged checkout artifact on Java 11.
It demonstrates the exercised retained APIs, not complete source or binary compatibility
across the library, platforms, or removed DSLs.

The [historical recording test](../../verification/historical-recording/README.md)
strictly replays a rotated pending-timer recording written by beta.4 on JVM.
This is a specific format/behavior fixture, not a guarantee that every old file or changed
application definition remains executable. Rehearse your own saved state and recordings
against the matching definition and codec versions. A view-only recording remains distinct
from an executable replay.

Recompile applications that use the removed APIs, align all Actron modules to the same
released version, and run their own migration and runtime checks.
