# Verification of same-activation Latest ownership (checkout)

A new `ConcurrencyPolicy.Latest` registration revokes the previous owners of its lane at
the decision commit boundary. The executor can still have those handlers running or queued
until it processes the decision. Results, completion, failure and abandonment from revoked
registrations must be stale, including before the cancellation message is processed. A
registration in another lane or a new sequential registration must not by itself revoke an
existing owner.

## Finite decision model

[LatestOwnershipReferenceTest](src/commonTest/kotlin/actron/statechart/machine/LatestOwnershipReferenceTest.kt)
explores all reachable settled ownership states under four registered command identities in
one fixed activation. The operation alphabet is registration of Latest or Sequential in
the search lane, registration in the unrelated lane, and Result/Complete/Fail/Abandon for
every issued identity. It intentionally includes late terminal inputs that might be
produced by the executor; this is a check of decision eligibility, not a claim that every
synthetic terminal input can come from the physical scheduler. A result can be a streamed
value and does not finish its owner; failure both removes the owner and delivers its
typed failure action. Terminal notifications from absent owners are ignored.

The state key is issued count, the retained identity/lane set and the most recent accepted
result/failure value. Revision is compared as a delta on every edge (not used as a model
key because this chart has no revision-dependent guards); actual activation identity and
registration counters remain observable and are checked. Breadth-first traversal retains
the shortest representative prefix for each reachable state; comparing each edge to the
actual `Machine.decide` produces a concrete shortest-prefix failure. For the declared
bound this is 689 reachable states and 10,648 enabled edges. There is no symmetry reduction
or wall-clock ordering assumption.

## Real executor interleaving

[LatestOwnershipThreadingJvmTest](src/jvmTest/kotlin/actron/statechart/machine/LatestOwnershipThreadingJvmTest.kt)
uses a real `Dispatchers.Default` execution scope and Store dispatcher, and two dedicated
producer threads. An earlier committed retained effect intentionally blocks the scheduler
actor in a test-only listener via a latch; the old request and an unrelated request are
already running, and a sequential command in the old lane is queued. A new Latest request
then commits on the Store while the scheduler remains blocked. Only after observing that
commit are the producer threads released to send the old results and an unrelated result;
the old handler is permitted to return normally or throw while the gate is still held.
A channel of actual decision observations witnesses that the old results and terminal
input were ignored and that the unrelated result was accepted. After opening the gate,
abandonment of the old running and queued registrations must also be stale, and the fresh
result is accepted. A separate close scenario closes the Store in the same gap and
proves that the replacement never starts and no late result commits.

There are no sleeps or probabilistic race assumptions. Timeouts bound a blocked test;
latches and actual decision observations select the interleaving. The listener is
deliberately blocking for testing; application effect listeners must remain short.

Run:

```sh
./gradlew :actron-statechart:jvmTest --tests '*LatestOwnershipReferenceTest' --tests '*LatestOwnershipThreadingJvmTest'
./gradlew :actron-statechart:jsNodeTest :actron-statechart:wasmJsNodeTest
./gradlew :actron-statechart:iosSimulatorArm64Test
```

The finite model lives in commonTest and is intended to run across supported targets.
The real-thread gate lives in jvmTest. This does not model arbitrary thread schedules,
queue capacity, external effect idempotency, every concurrency policy, or persistence.
It complements the general bounded execution protocol, the existing close-race suite and
other platform verification. A finite-model pass does not establish universal
thread safety for arbitrary application code.
