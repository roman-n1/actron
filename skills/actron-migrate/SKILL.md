---
name: actron-migrate
description: Inspect Kotlin features, identify state machines, and plan or implement incremental adoption of Actron in ViewModels, Decompose components, or other screen owners. Use when moving an existing feature to Actron or deciding where its state, transitions, effects, and lifecycle should live.
---

# Find and introduce an Actron machine

Start with the behavior the user wants to preserve or add. A ViewModel,
Decompose component, or presenter is a host, not automatically a machine
boundary. Find the existing machine first if there is one. When there isn't,
look for one workflow whose allowed decisions or cancellation rules change:
search, checkout, forwarding, or a request with retry. Don't wrap a plain
read-only stream in a machine just because it comes from a component.

## Inspect one user journey

1. Find the UI entry point, component/ViewModel, its state writers and flows,
   effect or repository calls, and tests. Trace one real event to its rendered
   result, including where the owner starts, cancels and restores work. Recover
   transitions from the reducer branches or callback writes: source, input,
   condition, next state. Keep ignored inputs and effects that don't change
   state separate; an unchanged state does not imply nothing happened. Record
   the actual file paths. Find the resolved Actron version and target platforms
   before choosing APIs; don't suggest main-only APIs for a released artifact.
2. Decide who owns every relevant fact. State used to make the next decision
   belongs in machine context. Derived flags and counts stay derived; Paging
   streams, cached rows, navigation stacks and widget handles stay with their
   owners. Persist only an explicit, bounded restore contract.
3. For each candidate phase ask: does it change the allowed inputs, an
   invariant, or the lifetime of pending work? If not, prefer a field or a
   projection, or leave it out. Use typed phases for incompatible behavior.
   Reject impossible value combinations in the model; separately test whether
   guarded graph paths are reachable. Treat duplicate inputs, late results,
   cancellation and restoration as scenarios, not extra boolean flags.

For Decompose, keep child identity and navigation with the parent component;
pass actions in and recognized outputs out. Check the existing
`ComponentContext`, lifecycle, retention and StateKeeper contracts. A retained
Store must not capture the transient component or its observation scope. Read
the Actron Decompose guide for the installed version before using retention
or restoration helpers. Keep independent child workflows in separate machines
unless the feature needs one atomic snapshot.

## Audit which states can actually occur

Use [actron-minimize](../actron-minimize/SKILL.md) when available. Inventory the old control
modes, exclude invalid combinations at construction, and compare future behavior before merging
reachable modes. Keep actual concurrent phases and recovery information; report unknown reachability.

List the initial states and other legal entry paths (restore, deep links, parent
or external events, as applicable). For a candidate phase or state combination,
trace incoming edges with guards, data invariants, and any timer/effect results:

- **Reachable:** include one concrete event sequence and its necessary inputs.
- **Unreachable under the stated model:** explain why every legal entry is
  excluded, or give the invariant that rules out the combination and show how
  allowed transitions preserve it. Encode impossible combinations in the types
  or constructor checks instead of adding a branch to handle them.
- **Not established:** if the search is bounded or the outcome depends on
  unknown input, restoration, or an opaque rule, describe the gap and add a
  case to check. Don't delete a state because one trace or test didn't reach it.

Distinguish a forbidden **direct transition** from an unreachable **phase**.
When the new model forbids an old shape, check whether persisted versions or
link entry points can still create it, and plan normalization or migration
before removal. Include the evidence and assumptions in the plan; when
implementing, turn a concrete witness and a forbidden input into tests.

## Select production versus developer dependencies

Use the published version's [BOM installation guidance](../../README.md#installation).
The BOM aligns versions; it does not make a dependency debug-only. Keep the Inspector and
time-travel integration out of `commonMain`/normal release: use `debugImplementation` and
`src/debug` in the Android application module, not `androidMain` of a single-variant shared
KMP library, or a separate developer-only KMP composition root. Keep the test kit in tests.
Verify the actual release classpath/package using [release isolation](../../doc/guides/release-boundary.md);
a visibility flag alone is not evidence. Optional telemetry needs an explicit app decision.

## Plan, then implement the requested slice

- **Plan:** show the starting file paths, one candidate machine boundary, which
  data to keep/derive/leave outside and who owns it, and a transition table:
  source, input, guard, next phase, effect or output. Include what stays
  untouched, one reversible change order, and tests for success, a refused or
  stale input, and lifecycle when relevant. Mark where actual behavior was not
  observed. A planning request does not authorize edits.
- **Implement:** when asked to migrate or build, use that plan to implement the
  smallest useful slice. Keep existing callers and lifecycle adapters where
  possible. Write a distinguishing test, implement the existing Actron DSL and
  wire the real entry point. Remove the old writer for the moved facts, rather
  than synchronizing two reducers. Run the module's actual tests; distinguish
  verified paths from pending platform or runtime checks.
- Use `actron-model` for current DSL and effect conventions, and `actron-test`
  for virtual time and machine tests, if available. In an Actron checkout,
  the [state cookbook](../../doc/guides/state-cookbook.md) has a worked
  selection/forwarding example and [the Decompose guide](../../actron-decompose/README.md)
  covers component integration. If copied elsewhere without the other skills,
  use the resolved version's examples and local code; do not assume those
  relative paths exist.

For paged forwarding, model stable selected IDs and the frozen send operation.
Keep `PagingData` and the page loading state outside the machine. Preserve
selection when an unrelated page is unloaded, and test that a partial failure
retries only the failed recipients.

In the Actron checkout, the [executable forwarding scenario](../../actron-statechart/src/commonTest/kotlin/actron/statechart/machine/PagedForwardingCookbookTest.kt) tests these decisions through a real Store without a Paging dependency.
