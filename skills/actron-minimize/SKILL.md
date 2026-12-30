---
name: actron-minimize
description: Minimize the representable and reachable state space of Actron machines, contracts and UI projections without losing behavior. Use before designing, changing, migrating or reviewing state, transitions, effects, and recovery.
---

# Minimize state, preserve behavior

The goal is the smallest **correct** model for the required observations and future decisions,
not the fewest Kotlin classes, graph nodes, flags or bytes. Treat runtime state, UI projections,
and verification abstractions separately. A smaller diagram need not mean fewer runtime states.

## Design rules

1. **Start from behavior.** List legal initial and restore paths, domain inputs and outcomes,
   required invariants, allowed actions, external effects and the lifetime of work. For each
   stored fact name its owner and the next decision or recovery that needs it.
2. **Use sums for alternatives, products for independent facts.** Represent exclusive phases
   with sealed variants or enums with real domain names. Place required data in its own variant.
   A product of independent choices has the product of their cardinalities; a disjoint sum has
   their sum. Count control modes separately from variable-sized payloads. Do not wrap each
   Boolean in a two-value enum or use absence as a disguised mode. Keep genuine independent
   choices independent: do not outlaw valid simultaneous work to make the count smaller.
3. **Make illegal values impossible at construction.** Use meaningful value types and constructor
   invariants for constraints that types cannot express directly. Ensure public factories, copy,
   deserialization, restore inputs and other entry points cannot bypass them. Follow Actron's
   absence policy; do not make a new nullable or Boolean protocol at component/UI boundaries.
4. **Store facts, derive views.** Remove duplicate writable flags, counts and statuses when the
   authoritative information is complete. A page size is not a server's total count. Put
   transient focus, widgets and scroll with the UI; keep transport and caches with their owner.
   Do not move them merely to hide state or introduce a second mutable reducer.
5. **Publish a coherent immutable snapshot.** Update correlated values as one machine transition,
   not two observable intermediate commits. Avoid mutable aliases and shallow copying of
   mutable payloads. Map to a typed immutable UI model with exhaustive branches; do not
   regenerate independent loading/error/data flags or decision logic in Compose, Qt or other UI.
   A read-only local UI choice may stay with UI under its presentation rules.

## Additional reduction techniques

| Technique | Actron application | Limit |
| --- | --- | --- |
| Reachability pruning | Explore legal starts, restore, parent/group inputs, action/guard/result/timer transitions; remove genuinely unreachable modes. | Missing coverage, bounded searches and a graph's possible edges are not proofs of unreachability. |
| Observational equivalence / partition refinement | Group modes by contract-visible observations, then split groups when an input produces different behavior or leads to a different group. Consider merging only the surviving equivalent modes. | Preserve effects, refusals, guard outcomes, entry/exit, timer/cancellation, recovery, graph/recording contracts. Same UI is insufficient. |
| Hierarchical statecharts | Factor shared parent rules and lifetime into a parent state; child states describe the actual variations. | Does not itself reduce reachable configurations; moving an exit, enter or timer changes semantics unless proven equivalent. |
| Orthogonal regions / decomposed machines | Model truly concurrent phases in parallel regions when one coherent snapshot is required; use MachineGroup typed routes for separately owned workflows. | The global reachable space can still be a Cartesian product; separate stores do not share an atomic commit. Do not omit synchronization constraints. |
| Data parameterization | Replace an enum/state type per arbitrary ID, page or retry number with one phase carrying a typed payload. | The concrete value space may remain large; retain identities, retry counts or permissions whenever behavior depends on them. |
| Canonicalization | Normalize equivalent input representations at their boundary (e.g. stable set identity for unordered selections). Retain only the history sufficient for the next decision. | Preserve ordering if it affects rendering, effects, audit, restoration or the contract; never discard history required by Inspector/checkpoints. |
| Verification abstraction | Abstract data into behavior-relevant classes and explore a finite model (e.g. empty/nonempty; matching/stale attempt; before/at/after deadline). | Test representative boundaries against real production behavior. Abstraction is property-specific; it is not permission to change production data. |
| Symmetry and partial-order reduction | In an explicit test/model-checking exploration, identify interchangeable identities or independent event orders and explore justified representatives. | Only with evidence of identity symmetry or commutation, preserved observations and required properties. Never suppress real queued actions or skip ordering/race tests just because they look similar. |

For a finite deterministic complete automaton, classic minimization removes unreachable states
and refines equivalence classes until stable. For a finite deterministic reactive model,
compare the specified state observations and transition outputs, treating ignored inputs as
behavior too. If all reachable states are pairwise distinguishable by some legal continuation,
the model is minimal relative to that finite contract. A general Actron machine has Kotlin
guards, arbitrary typed values, hierarchy, timers, effect results and recovery; finite DFA
minimization is an analogy and an algorithm for suitable explicitly finite models, not
a universal automatic transformation. The checkout provides a
[finite model audit](../../actron-test/finite-model-audit.md) for a caller-declared closed table,
not an automatic production minimizer. For a CLI-only agent, the [checkout fixture](../../actron-test/finite-model-audit.md#inspect-the-checkout-fixture-from-a-local-cli)
returns bounded JSON for its actual pure Machine table. `compare` exit 1 means
an actual shortest distinction, exit 0 equivalence under its declared contract,
exit 2 rejection. Do not treat this synthetic fixture as an audit of an arbitrary app.

## Companion principles

- **Invariants by construction and transition preservation:** validate input boundaries and
  verify the invariant after every legal transition, including recovery. Test rejection of
  invalid shapes; keeping one fewer flag must not weaken correctness.
- **Deterministic decisions and explicit inputs:** given the same state and input, the pure
  decision has the same result. Inject clocks, IDs and randomness; execute IO outside the
  decision and deliver typed outcomes. Replay must not repeat live effects.
- **One authority and high cohesion:** place each decision where its data and lifetime live.
  Use typed routes instead of a second writable view or hidden component-to-component callbacks.
  Do not redesign public runtime callback extension points merely to satisfy a UI rule.
- **Explicit temporal identity and effect ownership:** activation, attempt or operation identity
  is not redundant if it prevents a stale response or duplicate write. Cancel owned work at
  the correct boundary; preserve revision/identity checks and reconciliation of uncertain
  writes. Do not conflate cancellation with guaranteed delivery or exactly-once execution.
- **Safety and progress:** list what must never happen (invalid snapshot, stale commit, duplicate
  confirmed write) and what should eventually happen under stated assumptions (accepted result,
  cancellation or recovery resolves work). Do not promise progress from an unresponsive external
  service or unbounded fairness. Test enabled behavior as well as ignored inputs.
- **Behavioral refinement:** a refactor preserves the public observations, effect ordering,
  cancellation and persistence contract. A type-safe projection may collapse distinctions that
  the owner still needs. For example, two failed requests can share one error UI, yet must retain
  their distinct operation identities for Retry. Preserve diagnostics and compatible data formats
  unless a deliberate contract change is agreed.

## Review and verification

- Record the before/after control-mode count (exact or upper bound), which invalid combinations
  disappear, and which valid combinations remain. Do not invent counts for unbounded data.
- Inventory reachable modes and concrete witnesses from all permitted entry paths. Label
  unresolved reachability as unknown, not absent.
- For a proposed merge of modes, supply the equivalence argument for outputs and every relevant
  input and continuation, or a distinguishing scenario that shows why they must remain separate.
  For finite abstractions, state the input alphabet, observation contract, bounds and exclusions.
  Use the finite audit only with an explicit total table; use its shortest distinguishing input
  sequence to write a typed test against the real machine.
- Verify with the resolved Actron version's `actron-test` driver and the actual production
  entry point: success, refusal, duplicate input, stale result, timer/exit/re-entry, restore,
  independent-region preservation and old snapshot immutability where applicable. Check mapper
  exhaustiveness and no inconsistent intermediate UI snapshot.
- Review new contracts for independent flags, optional payloads, mutable aliases and bypassable
  invariants even if no static guard covers them. Existing guards and baselines remain in force;
  never add suppressions or grow exception lists to fit a model. A green lint result, bounded
  exploration or full transition coverage does not by itself establish global minimality.

## Further reading

- J. E. Hopcroft, [An n log n algorithm for minimizing states in a finite automaton (1971)](https://www.cs.cmu.edu/~cdm/resources/Hopcroft1971.pdf).
- D. Harel, [Statecharts: A visual formalism for complex systems (1987)](https://www.weizmann.ac.il/math/harel/sites/math/harel/files/users/user50/Statecharts.pdf).
- W3C, [SCXML 1.0, hierarchy, parallel regions and history](https://www.w3.org/TR/scxml/). Consult Actron's own contracts for its execution semantics, not an assumption of SCXML conformance.
- E. M. Clarke, O. Grumberg, D. E. Long, [Model checking and abstraction (1994)](https://www.cs.cmu.edu/~emc/papers/Papers%20In%20Refereed%20Journals/Model%20Checking%20and%20Abstraction94.pdf).
- [Spin theoretical background and partial-order reduction literature](https://spinroot.com/spin/theory.html); [Symmetry Reductions in Model Checking](https://www.cs.cmu.edu/~emc/papers/Conference%20Papers/Symmetry%20Reductions%20in%20Model%20Checking.pdf).

In the Actron checkout, apply the related modeling, migration, testing and presentation skills.
Outside the checkout use the installed Actron version and local code; do not assume sibling
skills or APIs are installed.
