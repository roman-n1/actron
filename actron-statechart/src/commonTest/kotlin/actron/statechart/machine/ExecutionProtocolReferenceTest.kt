@file:OptIn(ExperimentalCoroutinesApi::class)

package actron.statechart.machine

import actron.core.Action
import actron.core.Event
import actron.core.ExceptionHandler
import actron.core.InputAttribution
import actron.statechart.ActionMatcher
import actron.statechart.AtomicState
import actron.statechart.CompoundState
import actron.statechart.EffectKey
import actron.statechart.StateChartDefinition
import actron.statechart.StateId
import actron.statechart.Transition
import actron.statechart.machine.ExecutionProtocolReference.Ack
import actron.statechart.machine.ExecutionProtocolReference.Collector
import actron.statechart.machine.ExecutionProtocolReference.Input
import actron.statechart.machine.ExecutionProtocolReference.Mutant
import actron.statechart.machine.ExecutionProtocolReference.Owner
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes

class ExecutionProtocolReferenceTest {
    @Test
    fun allReachableReferenceEdges_preserveTheExecutionContract() {
        val explored = ExecutionProtocolReference.explore()
        assertTrue(explored.failures.isEmpty(), explored.failures.firstOrNull().toString())
        // These are exact counts for the declared finite bounds, not a coverage percentage.
        assertEquals(294, explored.states)
        assertEquals(2449, explored.edges.size)
    }

    @Test
    fun deliberatelyBrokenProtocols_haveShortestCounterexamples() {
        val cases =
            mapOf(
                Mutant.StaleResult to listOf(Input.Request, Input.Request, Input.Result(1)),
                Mutant.PostCompletionResult to listOf(Input.Request, Input.Complete(1), Input.Result(1)),
                Mutant.LateAfterClose to listOf(Input.Request, Input.Close, Input.Result(1)),
                Mutant.WrongCompletion to listOf(Input.Request, Input.Request, Input.Complete(1)),
                Mutant.DropOnUnsubscribe to listOf(Input.Request, Input.Result(1), Input.Subscribe, Input.Unsubscribe),
                Mutant.DropNewEffect to listOf(Input.Request, Input.Result(1)),
                Mutant.DuplicateAck to listOf(Input.Request, Input.Result(1), Input.Acknowledge(1), Input.Acknowledge(1)),
                Mutant.NoDelivery to listOf(Input.Request, Input.Result(1), Input.Subscribe),
            )
        assertEquals(Mutant.entries.filter { it != Mutant.Reference }.toSet(), cases.keys)
        for ((mutant, expected) in cases) {
            val failures = ExecutionProtocolReference.explore(mutant).failures
            assertTrue(failures.isNotEmpty(), mutant.toString())
            assertEquals(expected, failures.first().path, mutant.toString())
            assertTrue(failures.all { it.path.size >= expected.size }, mutant.toString())
        }
    }

    private sealed interface Act : Action {
        data object Request : Act

        data object Cancel : Act

        data class Result(
            val id: Int,
        ) : Act
    }

    private data class Received(
        val id: Int,
    ) : Event

    private val root = StateId("Root")
    private val idle = StateId("Idle")
    private val loading = StateId("Loading")
    private val content = StateId("Content")

    private val machine =
        Machine<Int, Act, Unit, Received>(
            DefinitionId("execution-protocol-reference"),
            DefinitionVersion("1"),
            StateChartDefinition(
                root,
                listOf(CompoundState(root, initial = idle), AtomicState(idle, parent = root), AtomicState(loading, parent = root), AtomicState(content, parent = root)),
                listOf(
                    Transition(idle, loading, ActionMatcher.of<Act.Request>("Request")),
                    Transition(loading, loading, ActionMatcher.of<Act.Request>("Request")),
                    Transition(content, loading, ActionMatcher.of<Act.Request>("Request")),
                    Transition(loading, idle, ActionMatcher.of<Act.Cancel>("Cancel")),
                    Transition(loading, content, ActionMatcher.of<Act.Result>("Result"), effect = EffectKey("remember")),
                ),
            ),
        ) {
            effect("remember") { _, action -> (action as Act.Result).id }
            onEnter(loading) { command(Unit) }
            onEnter(content) { event(Received(context)) }
        }

    private inner class Fixture(
        private val test: TestScope,
    ) {
        private val dispatcher = StandardTestDispatcher(test.testScheduler)
        private val execution = CoroutineScope(dispatcher + SupervisorJob())
        private val sinks = mutableMapOf<Int, ResultSink<Act>>()
        private val finishes = mutableMapOf<Int, CompletableDeferred<Unit>>()
        private val active = mutableSetOf<Int>()
        private val effectIds = mutableMapOf<Int, EffectId>()
        private val subscriptions = mutableListOf<Job>()
        private val deliveries = mutableListOf<Int>()
        private val errors = mutableListOf<Throwable>()

        private val store =
            MachineStore(
                machine,
                0,
                CommandHandler<Unit, Act> { command, results ->
                    val id = command.id.value.toInt()
                    sinks[id] = results
                    val finish = CompletableDeferred<Unit>()
                    finishes[id] = finish
                    active += id
                    try {
                        finish.await()
                    } finally {
                        active -= id
                    }
                },
                execution,
                coroutineContext = dispatcher,
                pendingEffectsConfig =
                    PendingEffectsConfig(
                        policy = { EffectPolicy.Retained() },
                        maxRetained = ExecutionProtocolReference.MAX_REQUESTS,
                        listeners =
                            listOf(
                                object : EffectListener<Received> {
                                    override fun onQueued(
                                        input: InputAttribution,
                                        effect: PendingEffect<Received>,
                                    ) {
                                        effectIds[effect.event.id] = effect.id
                                    }
                                },
                            ),
                    ),
            ) {
                exceptionHandler(ExceptionHandler { errors += it })
            }

        init {
            store.start()
            test.runCurrent()
        }

        fun apply(input: Input): Ack {
            val ack =
                when (input) {
                    Input.Request -> {
                        store.dispatch(Act.Request)
                        Ack.NotRequested
                    }

                    Input.Cancel -> {
                        store.dispatch(Act.Cancel)
                        Ack.NotRequested
                    }

                    is Input.Result -> {
                        // This is the actual public handler sink, even if its owner already left.
                        sinks.getValue(input.id).result(Act.Result(input.id))
                        Ack.NotRequested
                    }

                    is Input.Complete -> {
                        // Returning from the actual handler produces CommandCompleted.
                        finishes.getValue(input.id).complete(Unit)
                        Ack.NotRequested
                    }

                    Input.Subscribe -> {
                        deliveries.clear()
                        subscriptions +=
                            execution.launch {
                                store.pendingEffects.subscribe().collect { delivery ->
                                    deliveries += delivery.event.id
                                    // Model one collector which holds its current delivery until it is cancelled.
                                    awaitCancellation()
                                }
                            }
                        Ack.NotRequested
                    }

                    Input.Unsubscribe -> {
                        subscriptions.removeLast().cancel()
                        deliveries.clear()
                        Ack.NotRequested
                    }

                    is Input.Acknowledge -> {
                        val id = effectIds[input.id] ?: EffectId(100L + input.id)
                        if (store.pendingEffects.acknowledge(id)) Ack.Accepted else Ack.Rejected
                    }

                    Input.Close -> {
                        store.close()
                        subscriptions.forEach(Job::cancel)
                        subscriptions.clear()
                        deliveries.clear()
                        Ack.NotRequested
                    }
                }
            test.runCurrent()
            return ack
        }

        fun assertState(
            expected: ExecutionProtocolReference.State,
            path: List<Input>,
        ) {
            val snapshot = store.currentState
            val note = path.toString()
            assertEquals(expected.revision, snapshot.revision, note)
            assertEquals(expected.value, snapshot.context, note)
            assertEquals(expected.owner != Owner.Idle, snapshot.isActive(loading), note)
            val registered = if (expected.owner is Owner.Running) setOf(CommandId(expected.owner.id.toLong())) else emptySet()
            assertEquals(registered, snapshot.commands.keys, note)
            for (command in snapshot.commands.values) {
                assertEquals(snapshot.activations.getValue(loading), command.scope, note)
            }
            assertEquals((1..expected.issued).toSet(), sinks.keys, note)
            assertEquals(if (expected.closed) emptySet() else registered.map { it.value.toInt() }.toSet(), active, note)
            assertEquals(
                expected.effects.map { Triple(it.id, it.attempts, expected.collector == Collector.Handling(it.id)) },
                store.pendingEffects.pending.map { Triple(it.event.id, it.attempts, it.handling) },
                note,
            )
            val collector = expected.collector
            assertEquals(if (collector is Collector.Handling) listOf(collector.id) else emptyList(), deliveries, note)
            assertTrue(errors.isEmpty(), "$note: $errors")
            if (expected.closed) assertEquals(Admission.Closed, store.admit(Act.Cancel), note)
        }

        suspend fun close() {
            store.closeAndJoin()
            execution.cancel()
            test.runCurrent()
        }
    }

    /**
     * Replay the shortest prefix to each reachable source state followed by each enabled edge,
     * against a real Store and public handler/effect ports. This is every edge of the abstract
     * graph, not every unbounded schedule or every physical thread interleaving. The real-pool
     * concurrency tests remain a separate obligation.
     */
    @Test
    fun everyReferenceEdge_matchesARealMachineStore() =
        runTest(timeout = 3.minutes) {
            val explored = ExecutionProtocolReference.explore()
            assertFalse(explored.edges.isEmpty())
            for (edge in explored.edges) {
                val fixture = Fixture(this)
                try {
                    var model = ExecutionProtocolReference.State()
                    fixture.assertState(model, emptyList())
                    for ((index, input) in edge.path.withIndex()) {
                        val expected = ExecutionProtocolReference.step(model, input)
                        val path = edge.path.take(index + 1)
                        assertEquals(expected.ack, fixture.apply(input), path.toString())
                        fixture.assertState(expected.state, path)
                        model = expected.state
                    }
                    assertEquals(edge.after.state, model)
                } finally {
                    fixture.close()
                }
            }
        }
}
