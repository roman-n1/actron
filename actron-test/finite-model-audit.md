# Audit a finite model before simplifying it

**Run from a checkout.** This is a new test-kit API in the repository, not a feature
of the published [beta.4](https://github.com/roman-n1/actron/tree/v1.0.0-beta.4).
Use `actron-test` in a test source set, never as a dependency of application runtime.

Two errors can render the same screen and still require different requests on Retry.
A graph and its transition coverage cannot tell you whether it is safe to replace
those configurations with one. Declare a small finite model of the behavior you want
to preserve and ask `auditFiniteModel` for equivalents and a distinguishing sequence.

```kotlin
import actron.statechart.test.FiniteDifference
import actron.statechart.test.FiniteModelState
import actron.statechart.test.FiniteModelTransition
import actron.statechart.test.FiniteStateComparison
import actron.statechart.test.auditFiniteModel
import kotlin.test.assertEquals

fun auditRetryModes() {
    val audit = auditFiniteModel(
        states = listOf(
            FiniteModelState("first", "Error"),
            FiniteModelState("duplicate", "Error"),
            FiniteModelState("otherQuery", "Error"),
        ),
        inputs = listOf("Retry"),
        entries = listOf("first", "duplicate", "otherQuery"),
        transitions = listOf(
            FiniteModelTransition("first", "Retry", "first", listOf("request:Moscow")),
            FiniteModelTransition("duplicate", "Retry", "duplicate", listOf("request:Moscow")),
            FiniteModelTransition("otherQuery", "Retry", "otherQuery", listOf("request:Kazan")),
        ),
    )

    assertEquals(
        listOf(listOf("first", "duplicate"), listOf("otherQuery")),
        audit.equivalenceClasses,
    )
    assertEquals(FiniteStateComparison.Distinguished(listOf("Retry"), FiniteDifference.StepObservation), audit.compare("first", "otherQuery"))
}
```

This small table describes an abstract observation contract, not the implementation
of Weather's network or loading lifecycle. It intentionally records the request
payload rather than just the next UI phase. The shortest distinguishing input tells
you which test to write against your real `Machine`.

## What the result means

- `reachable` and `unreachable` are relative to the declared legal entry configurations,
  including restore paths. They are not inferred from missing test coverage.
  `reachablePaths` identifies the entry and a shortest input prefix for every reachable
  configuration, so a distinguishing suffix can be replayed from both paths.
- `equivalenceClasses` partitions reachable configurations under the specified state
  observations and step observations. Each class includes all its configurations,
  including singleton classes. Compare any declared pair with `compare`.
- `Equivalent` means no continuation in this closed deterministic table can distinguish
  the pair. `Distinguished(inputs, difference)` contains a shortest sequence and identifies whether
  a state or step observation differs first; an empty sequence
  means the starting observations already differ. When several sequences are equally
  short, declared input order breaks ties.
- A missing row, duplicate state/input/row, unknown source/target/entry or declared
  model over 128 configurations or 64 inputs rejects the audit. There is no partial
  result that can be mistaken for a proof. Every state/input pair, including a rejected
  or ignored input, must have its own explicit row.

Use immutable IDs and observation values with meaningful equality. Include the
domain facts, outcomes, ordered commands/events, timers, cancellation, restore and
other observables relevant to your contract. A finite alphabet may represent
carefully chosen classes of inputs, but claiming that it covers a real Kotlin
machine is your responsibility. The auditor does not inspect arbitrary guard bodies,
run side effects, generate a reduced production machine, or prove that an incomplete
abstraction represents the application.

## Inspect the checkout fixture from a local CLI

Select the checked-out, application-owned synthetic fixture (no MCP SDK, no
model file decoder). It constructs all rows with the actual pure `Machine`
and calls the same `auditFiniteModel` as the test API. It does not infer a
closed behavioral model from an application recording or a structural graph.

```sh
./gradlew :behaviour-review:writeFiniteAuditClasspath --no-configuration-cache
CP="$(cat verification/behaviour-review/build/finite-audit/classpath.txt)"
java -cp "$CP" actron.review.FiniteAuditCli audit
java -cp "$CP" actron.review.FiniteAuditCli compare loading1 loading2
java -cp "$CP" actron.review.FiniteAuditCli compare done1 done2
```

The JVM entry emits exactly one JSON object. `audit` returns exit 0 with the
finite alphabet, reachable/unreachable IDs, shortest paths and equivalence
classes. `compare` returns 0 for equivalent, 1 for distinguished (the shortest
input word and first differing observation kind), 2 for rejection. The fixture's
`loading1` and `loading2` have the same visible configuration but are
separated by `Found(1)`. `done1` and `done2` are equivalent under this explicitly
effect-free contract. `outside-entry` is excluded from declared legal entries,
not asserted unreachable in the real world. Only declared symbolic IDs are
accepted; no paths, commands or raw payloads are interpreted. The JSON is a
local reporting projection, not a new canonical Actron recording format.

Run the independent real-process acceptance with
`./gradlew :behaviour-review:verifyFiniteAuditCli --no-configuration-cache`.
For your own application build the same finite table using the typed test-kit
API above, not by accepting untrusted classpaths or executing artifact data.
The checkout includes a narrow example of rendering the validated result;
this is not a generic application CLI or a published API.

## From the counterexample to a design check

1. Use [graph diagnostics](../actron-statechart/README.md#automatic-graph-diagnostics)
   to identify structural candidates, not to infer behavioral equivalence.
2. Build the closed model and audit it. If two modes differ, express the witness
   with the real typed inputs and verify it against the production definition.
3. Use [machine exploration and invariants](statechart-testing.md#model-based-testing)
   for real bounded scenarios. Record generator, strategy, depth and budget;
   `truncated == false` alone does not establish closure.
4. For a compatible recorded run, `ReplaySession.verification()` checks the same
   definition against the original input order without running the live effects.
   Cross-version sampled comparison is a separate, bounded observation contract.

Run the actual tests from the repository root:

```sh
./gradlew :actron-test:jvmTest --tests '*FiniteModelAudit*Test'
./gradlew :actron-test:jvmTest --tests '*BoundedExplorationOracleTest'
```

The [finite model tests](src/commonTest/kotlin/actron/statechart/test/FiniteModelAuditTest.kt)
cover restore entries, equivalent modes, differences in outgoing requests, shortest
multi-step witnesses and rejection of malformed tables. The
[independent oracle](src/commonTest/kotlin/actron/statechart/test/FiniteModelAuditOracleTest.kt)
enumerates short words on seeded, complete four-configuration models to cross-check
the result. The [decision-table integration test](src/commonTest/kotlin/actron/statechart/test/FiniteModelAuditMachineTest.kt)
uses the actual pure Machine to construct a closed five-configuration table and replays
the distinguishing input at the same virtual time. The [bounded exploration witness](src/commonTest/kotlin/actron/statechart/test/BoundedExplorationOracleTest.kt)
uses a real machine to distinguish request revisions at the same virtual time.

For agent-assisted design, start with [actron-minimize](../skills/actron-minimize/SKILL.md).
Do not export private state or raw command payloads in shared reports; the examples use
synthetic observations.
