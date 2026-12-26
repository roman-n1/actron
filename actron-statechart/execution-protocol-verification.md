# Bounded execution-protocol verification (checkout)

The test-only [reference protocol](src/commonTest/kotlin/actron/statechart/machine/ExecutionProtocolReference.kt)
is an independent finite model of one state-owned command and the retained effect produced
by a successful result. It does not import the runtime or define a public state-machine API.

## Contract and scope

The initial configuration is already started. A request enters a new activation and registers
an independent command. Repeating the request exits the previous activation and allocates
a fresh command identity. `Cancel` exits without publishing a result. Returning from a live
handler completes its command while leaving the activation active; a subsequent result from
that same completed command cannot publish anything. A live result commits and emits a
retained effect atomically as part of the decision (delivery occurs afterwards).

The model intentionally distinguishes an idle activation, a running registered owner, and
an active activation whose command completed. It retains the issued request identities for
previously acquired result sinks. At most two requests and two sequential collector
lifetimes are allowed. A subscriber holds its current delivery until cancelled; after
acknowledgement it remains blocked, so the next delivery requires a new collector.
Retained effects use an unlimited retry policy and capacity two (no overflow). Acknowledgement
is by effect identity, not proof of exactly-once external side effects. Closure freezes the
committed snapshot and clears retained effects.

The finite alphabet is request/reenter, cancel, result(1/2), complete(1/2), subscribe,
unsubscribe, acknowledge(1/2) and close. A result or completion requires a previously
acquired sink; an acknowledgement may name a missing effect. Request and subscription
creation cease at their respective bounds. A late result, completed handler, repeated close
and repeated acknowledgement remain observable no-ops where applicable.

The safety and progress checks are independent edge predicates:

- Only the currently registered, open command may commit a result or deregister itself by
  completion. A stale input cannot change the snapshot, including its revision.
- Closing prevents later results from committing and leaves no pending effects.
- A successful result retains its effect, even without a subscriber. Unacknowledged
  effects disappear only on close or acknowledgement; a matching acknowledgement succeeds
  once. A waiting collector must receive an available effect at the settled boundary.
- Effect identities are distinct; attempts are bounded by collector lifetimes.

## Exhaustiveness and negative controls

Breadth-first search enumerates the complete reachable abstract graph, **294 states and
2,449 enabled edges** for these bounds. The state key preserves the observable facts
required by the contract, including command identity, registration, snapshot revision,
pending effect order/attempt count and collector ownership. The first shortest path to each
state is retained, and every enabled outgoing edge is checked; the first failing edge gives a
shortest counterexample in this alphabet.

The suite deliberately breaks the reference protocol eight ways: accepting an old command
after reentry, accepting a result after completion, accepting a late result after close,
completing the wrong owner, dropping an effect when a collector goes away, dropping a newly
emitted effect, returning success for a duplicate acknowledgement, and failing to deliver to
a waiting collector. The tests assert the exact shortest failing schedules. These are
executable **reference-model mutation controls**, not a whole-runtime mutation score.

## Differential check with the real Store

For each of the 2,449 abstract edges, the corresponding shortest prefix and edge are replayed
through a fresh real `MachineStore`. Requests use normal dispatch, outputs use the actual
public `ResultSink` captured by a command handler (including after that handler was cancelled
or completed), and completion releases the handler from a deferred. The retained-effect
collector, public acknowledgement, and Store close are real. Virtual time settles each
step and assertions compare revision, value, activation and registration ownership, started
and active handlers, effect identity/order/attempt/handling state and acknowledgement result.
A comparison failure displays the exact prefix. No arbitrary internal input injection is
needed. The differential test also checks that a closed Store refuses admission.

Run the suite from the repository root:

```sh
./gradlew :actron-statechart:jvmTest --tests '*ExecutionProtocolReferenceTest'
./gradlew :actron-statechart:jsNodeTest :actron-statechart:wasmJsNodeTest
./gradlew :actron-statechart:iosSimulatorArm64Test
```

The same `commonTest` source runs in applicable target suites. These tests are exhaustive
over **this finite settled model**, not every unbounded execution of arbitrary Kotlin code,
nor every physical scheduling interleaving. They don't model concurrent subscribers, queue
overflow, lane policies (including Latest), timers, durable or external effects, arbitrary
command payloads, or simultaneous close/commit. Real-thread admission/close races and the
existing scheduler, mailbox and cancellation tests remain required. External operations
such as payment need their own idempotency/reconciliation contract; a Store acknowledgement
does not prove an external write happened exactly once.
