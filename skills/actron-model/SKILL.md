---
name: actron-model
description: Design and integrate Actron state machines using its typed Kotlin DSL, choose the relevant modules, and connect execution and Compose UI. Use for Actron-based application or library changes.
---

# Build with Actron

Find the Actron checkout or the consumer's resolved Actron version first. Paths below are
relative to that checkout, not to the installed skill directory. If source is unavailable,
use documentation matching the installed artifact version; do not present branch-only APIs
as released features.

For module selection, read [references/modules.md](references/modules.md). For API shape,
start with `README.md`, `doc/guides/machine-mvi.md` and the relevant module README, then inspect
the signatures in `actron-statechart/src/commonMain/kotlin/actron/statechart/machine/`.

## Modeling decisions

Apply [actron-minimize](../actron-minimize/SKILL.md) before choosing a state or transition:
minimize representable invalid combinations and redundant facts while preserving every permitted
behavior, including cancellation, restore and effects. If the sibling skill is not installed,
use the resolved version's state cookbook and the same principle; do not claim formal minimality.

- Our concrete StateChart `Machine` is the only application reducer. Do not introduce a
  handwritten reducer interface, standalone Store DSL, or legacy coroutine chart adapter.
  `StoreBuilder` and `createRuntimeStore` are internal engine infrastructure.

- For a simple screen in a checkout that exposes the direct factory, start with
  `MachineStore<State, Action, Event>(id, version, initial, scope) { ... }`. Use
  `screenMachine<State, Action, Event>` for a reusable definition, recording, or advanced
  configuration (also the published beta.4 entry). Keep transitions visible in the state they leave. Use `target { ... }` to return the complete next state, optionally guarded
  by `guard { ... }`. Use `initialType` when initial data is supplied at runtime.
- In beta.4 and later, screen-local rules and entries receive the concrete source type.
  Use `state<Phase>(id = StateId("phase"))` for stable graph IDs and `guard("reason-key") { ... }`
  for a predicate label in diagnostics. A machine-wide `onEvent` receives the common state type.
- If this version supports `reenter()`, use it in a transition such as
  `on<Refresh> { reenter() }` to keep state data, cancel the old state's work and timers, and
  restart its entry. It declares an external self-transition; it is not an in-place update.
  Use `onEvent` for an output that does not restart the state. On older versions, check the
  declared self-transition syntax in the matching docs (for Weather's single-state screen:
  `target { state }`). Read/write bindings belong to parallel regions.
- In a screen's suspend `onEnter`, call the injected repository and dispatch its result.
  Cancellation propagates on exit or close. The Store validates results against the activation.
  An unfinished Loading entry can restart its read. Declare debounce and deadlines with
  `after` so a checkpoint retains the remaining duration. Use `event` for one-time outputs.
- Consume transient outputs with `store.event`. When a live Store should retain an effect
  across UI recreation, configure the policy with `pendingEffectsConfig = PendingEffectsConfig(...)`.
  Consume `store.pendingEffects` directly, or use
  `CollectPendingEffects(store.pendingEffects)` from `actron.statechart.compose`. Acknowledge only
  after handling. Expect possible redelivery and policy-driven discard; do not claim exactly-once
  delivery or persistence across process death.
- Use `typedStateMachine` for explicit commands, hierarchy/history and chart timers.
  Its `internal<Action>` updates avoid exit/re-entry. In the current checkout use
  `initial` for typed phases, `initialId` for manually named graph nodes, or root
  `region` declarations when the whole machine is parallel. The graph structure determines
  the shape; do not introduce a machine-kind flag or a dynamic-target migration DSL.
- Use parallel regions for concurrent phases within one machine/snapshot. For independently
  owned features, use separate machines and `MachineGroup` typed member routes. A route maps
  synchronously and carries zero or one action per event; separate routes provide fan-out.
  Group members retain separate queues and commits. Weather's `app/assembly/WeatherMachines.kt`
  demonstrates screen/current/hourly/advice composition, not a single parallel machine.
  Use hierarchical states for shared lifetime and typed invocation for parent-owned children
  requiring an atomic snapshot. Do not rebuild these contracts with flags or detached jobs.
- Keep action rules and guards pure. For machines that explicitly model commands, run work in
  command handlers. Results return as typed actions through the Store. Choose command scopes,
  lanes and cancellation policies to match the domain; do not bypass them with detached jobs.
  Prefer `commandHandler(onFailure = ...)` for one result or `commandHandlers { handle<T> ... }`
  for several command types. Map service errors to domain actions; cancellation propagates.
  Use the lower-level `CommandHandler` callback for streams. Registered handler matching is
  checked at execution time, not compile-time exhaustiveness.
- A Machine describes behavior; MachineStore owns queued processing. Use the documented
  processing/UI dispatch configuration. A dispatcher pool does not imply a dedicated OS thread.
  Do not mutate published state directly or claim all side effects run on the UI thread.
- For Decompose retention alone, use `retainedMachine` from `actron-decompose`: the keeper
  owns the Store and command scope, while observation capturing a component belongs to its
  lifecycle. Do not capture components in retained handlers. For coordinated restoration, use
  `RestorableComponent` and `sessionMachine` from `actron-decompose`. Where supported,
  a unique `savedStateKey` saves a bounded checkpoint in the parent's StateKeeper; this is
  independent of recording and falls back to navigation alone if the checkpoint cannot be saved.
- In Weather, components send typed messages through bridges, not component-to-component
  callbacks. Keep navigation in the parent and use `MachineGroup` for routes between Stores;
  it is a separate boundary from the component bridge.
- Decompose/Android navigation and saved-state integration belong in the application adapter. For an optional Android Navigation 3 host, follow the
  [verified entry-scoped ViewModel recipe](../../actron-persistence/README.md#optional-android-navigation-3-host): stable unique instance keys (even for identical destinations),
  saveable-state then ViewModel-store decorators, one `savedScreenStore` per entry owner.
  The back stack, arguments and lifetime stay with the host; Actron restores the machine.
  Distinguish configuration change from OS process death; a fresh Bundle-owner simulation is not an actual killed process.

  The machine library must not depend on a navigator or an Android lifecycle.
  For other hosts, prefer scoped `projectState`/`combineStates` over a duplicate mutable
  owner; keep transient events separate. Follow [optional host guidance](../../doc/guides/machine-mvi.md#optional-navigation-and-di-hosts)
  for AppState, Voyager or Koin. Do not introduce a mandatory DI or alpha dependency;
  require concrete consumer evidence before adding a bridge.
- Definition IDs, versions and typed-state names participate in persistence. Evaluate version
  compatibility when renaming states, reordering transitions or changing executable rules.

## Design state for an existing screen

Use [actron-migrate](../actron-migrate/SKILL.md) to trace an existing screen,
plan a machine boundary or implement the first slice. Read the
[State modeling cookbook](../../doc/guides/state-cookbook.md) for paged chat
selection and forwarding. Keep the ViewModel or Decompose component as a
lifecycle adapter until behavior is verified.

- Keep immutable query/filter, selected stable IDs, and operation phase in the
  machine. Derive counts and checked/enabled flags; don't store them twice.
  Use typed phases for incompatible behaviors and validate value invariants,
  for example a Send batch must have at least one recipient.
- Keep `Flow<PagingData<T>>`, materialized pages, scroll hints, platform
  lifecycle, and transport/cache internals outside machine state. Expose the
  external list stream alongside the presentation state; create a new Pager
  only when its projected input changes, not when a row is selected.
- Preserve selection by domain ID across refresh and unloaded pages unless the
  product explicitly specifies clearing it. Dispatch domain actions from UI.
  Capture recipients when Send is accepted; match outcomes by operation or
  attempt. Retry confirmed failures only; reconcile uncertain writes.
- Migrate one user story at a time; don't keep an old ViewModel reducer writing
  the migrated facts. Check empty selection, off-page selection, duplicate Send,
  partial failure, and stale responses with `actron-test`. Verify Pager
  invalidation and lifecycle separately. A type-safe state shape is not proof
  of graph reachability; test guards and ignored actions.

In the Actron checkout, the [executable forwarding scenario](../../actron-statechart/src/commonTest/kotlin/actron/statechart/machine/PagedForwardingCookbookTest.kt) tests these decisions through a real Store without a Paging dependency.

## Implement and verify

Follow the module's nearest working example rather than inventing constructors. Weather is
under `examples/weather/shared/src/commonMain/kotlin/actron/example/weather/`; its root/components
show how to connect screen machines, their state-owned entry work, group routes and UI.

Use the smallest relevant tests and compile targets. New public Kotlin API requires the
repository's API dump/check workflow. Follow `AGENTS.md` for required checks, including the source absence guard
`./gradlew :nullability-guard:checkPolicy`; `checkNullability` additionally compiles the whole
project. This repository rejects nullable API/state shortcuts. Format changed Kotlin files
when needed, then run checks sequentially; do not format unrelated working-tree edits.

Report the resulting state/action/command flow, validation actually run and any behavior
that remains unverified. A skill does not authorize pushes, merges or deployment.
