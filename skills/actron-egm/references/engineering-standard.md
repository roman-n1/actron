# Actron engineering review standard

This is the domain standard for Actron EGM. When explicitly invoking the formal
upstream EGM skills, use it alongside their feature-spec and implementation-readiness
standards. The canonical rules are [AGENTS.md](../../../AGENTS.md); when a rule is
not applicable, explain why. Use concrete failures and testable acceptance criteria,
not slogans, line counts, or blanket claims of correctness.

| Area | Required design evidence / acceptance |
| --- | --- |
| GRASP, SOLID, high cohesion / low coupling | Assign responsibility to the owner of the required information; keep cohesive behavior together, explicit dependencies directed toward the core, stable narrow contracts. Identify current consumer/variation before introducing an abstraction. Inspect actual callers. |
| Total Null Safe | No new nullable API, explicit nullability, `!!`, `lateinit` or optional wrappers contrary to the [absence policy](../../../doc/guides/absence-policy.md); normalize absence at the external boundary using the allowed representation. Run source guard and relevant compile checks; no lint exceptions or expanded baseline. |
| Minimize state space | [actron-minimize](../../actron-minimize/SKILL.md): identify authoritative facts and legal entries; make impossible combinations unrepresentable, derive values, use hierarchy/orthogonal regions when justified. Equivalence requires matching observations of data, effects, rejection, cancellation and future behavior, not matching UI labels. |
| Invariants and determinism | Constructor/factory/copy/restore preserve invariants; every accepted transition preserves them. Same snapshot, input and explicit time/random/ID gives the same decision. Test pure logic and the production executor separately; replay does not rerun live effects. |
| Ownership, concurrency, safety and progress | Explicit lifecycle, command/timer ownership and cancellation, activation/revision identity, atomic publication, typed MachineGroup routes; no callbacks that bypass ownership. State forbidden observations and the assumptions needed for progress; test late results, re-entry and competing actions. No unconditional exactly-once or unbounded liveness claim. |
| Compose and other hosts | Preserve shared Kotlin presentation logic; UI renders immutable prepared snapshots, no public UiModel Boolean additions or Boolean logic forbidden by [Compose policy](../../compose-presentation/SKILL.md). Qt/native adapters forward observations and actions, not duplicate decisions. |
| Multiplatform and contracts | Prefer commonMain with narrow platform boundaries. Preserve API/ABI, format versions, dependency graph and debug/release separation; check the actual affected consumers. Differentiate target compilation, packaging, emulator/device runtime and published artifacts. |
| TDD+M | [testing-strategy](../../testing-strategy/SKILL.md): name observable contract, distinguishable mutation and exact assertion; establish RED (or pre-change GREEN for behavior-preserving refactor), then GREEN. Mutate applicable StateChart declarations and, when configured, actual Kotlin code on the appropriate runner. Record killed/survived/invalid/error/no coverage/timeouts, equivalence rationale and unrun coverage. A passing original suite is required; surviving real mutants need a test or a recorded unresolved finding. JVM PIT does not replace native/JS/Wasm evidence. |
| Behavior audit and counterexamples | Prefer real-machine scenario, generated invariant tests, finite-model/schedule audit and shortest counterexample where useful. State input alphabet, bounds, observations and assumptions; no exhaustive claim from bounded/truncated exploration. |
| Maintenance and publication | Keep tested usage, guides, skills, [capability map](../../../doc/guides/capabilities.md) and relevant ADRs consistent. Verify exact head CI, existing required checks and actual artifacts; do not weaken thresholds, suppressions or branch protection to get green. |

## Example of a differentiating criterion

A search at revision 2 is Loading after cancelling revision 1. Deliver the result
for revision 1 after the second request starts, then deliver revision 2.
The visible state and committed effect must belong only to revision 2.
Removing the stale-generation guard or ignoring ownership must make the regression
fail. If the declaration mutation is killed, report that mutant separately from
unmeasured mutations of the guard body. If the test only checks Loading labels,
it does not distinguish the outcomes.
