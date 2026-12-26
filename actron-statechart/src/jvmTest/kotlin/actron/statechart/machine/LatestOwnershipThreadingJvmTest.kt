package actron.statechart.machine

import actron.core.Action
import actron.core.Event
import actron.core.ExceptionHandler
import actron.core.InputAttribution
import actron.statechart.ActionMatcher
import actron.statechart.AtomicState
import actron.statechart.StateChartDefinition
import actron.statechart.StateId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Real threads; gates manufacture the commit-to-scheduler gap without sleeps or polling. */
class LatestOwnershipThreadingJvmTest {
    private sealed interface Act : Action {
        data class Latest(
            val name: String,
        ) : Act

        data class Sequential(
            val name: String,
        ) : Act

        data object Other : Act

        data object Pause : Act

        data class Found(
            val text: String,
        ) : Act
    }

    private data object PauseMarker : Event

    private enum class Ending { Return, Fail }

    private class Work {
        val sink = CompletableDeferred<ResultSink<Act>>()
        val finish = CompletableDeferred<Ending>()
    }

    private class DecisionSeen(
        val input: MachineInput<Act>,
        val outcome: DecisionOutcome,
    )

    private class SchedulerGate : EffectListener<PauseMarker> {
        private val entered = CountDownLatch(1)
        private val release = CountDownLatch(1)

        override fun onQueued(
            input: InputAttribution,
            effect: PendingEffect<PauseMarker>,
        ) {
            // The test intentionally blocks this callback. It is called by the real
            // command scheduler while applying the previous decision, before it sees
            // the next command's scheduling message. Production listeners must be short.
            entered.countDown()
            check(release.await(10, TimeUnit.SECONDS)) { "Test did not release the command scheduler" }
        }

        fun awaitPaused() {
            assertTrue(entered.await(10, TimeUnit.SECONDS), "Scheduler did not reach the gate")
        }

        fun open() = release.countDown()
    }

    private class Fixture {
        private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        private val active = StateId("Active")
        private val lane = LaneId("search")
        private val work = listOf("old", "queued", "other", "new").associateWith { Work() }
        val gate = SchedulerGate()
        val started = ConcurrentLinkedQueue<String>()
        val errors = ConcurrentLinkedQueue<Throwable>()
        val failureReported = CompletableDeferred<Unit>()
        val outcomes = Channel<DecisionSeen>(Channel.UNLIMITED)
        val committed = ConcurrentLinkedQueue<List<String>>()
        private val machine =
            Machine<List<String>, Act, String, PauseMarker>(
                DefinitionId("latest-threading"),
                DefinitionVersion("1"),
                StateChartDefinition(active, listOf(AtomicState(active)), emptyList()),
            ) {
                onAction(active, ActionMatcher.of<Act.Latest>("latest")) { command((action as Act.Latest).name, lane, ConcurrencyPolicy.Latest) }
                onAction(active, ActionMatcher.of<Act.Sequential>("sequential")) { command((action as Act.Sequential).name, lane, ConcurrencyPolicy.Sequential) }
                onAction(active, ActionMatcher.of<Act.Other>("other")) { command("other", LaneId("other"), ConcurrencyPolicy.Sequential) }
                onAction(active, ActionMatcher.of<Act.Pause>("pause")) { event(PauseMarker) }
                onAction(active, ActionMatcher.of<Act.Found>("found")) { context = context + (action as Act.Found).text }
                onAction(active, ActionMatcher.of<CommandFailure>("failure")) { context = context + "failure:${(action as CommandFailure).command.value}" }
            }
        private val observer =
            object : DecisionObserver<List<String>, Act, String, PauseMarker> {
                override fun onCommitted(
                    input: InputAttribution,
                    machineInput: MachineInput<Act>,
                    decision: Decision<List<String>, String, PauseMarker>,
                ) {
                    committed.add(decision.snapshot.context)
                    outcomes.trySend(DecisionSeen(machineInput, decision.outcome))
                }

                override fun onIgnored(
                    input: InputAttribution,
                    machineInput: MachineInput<Act>,
                    reason: IgnoreReason,
                ) {
                    outcomes.trySend(DecisionSeen(machineInput, DecisionOutcome.Ignored(reason)))
                }
            }
        val store =
            MachineStore(
                machine,
                emptyList(),
                CommandHandler<String, Act> { command, results ->
                    val task = work.getValue(command.command)
                    started.add(command.command)
                    task.sink.complete(results)
                    if (task.finish.await() == Ending.Fail) error("old handler failed")
                },
                scope,
                coroutineContext = Dispatchers.Default,
                observers = listOf(observer),
                pendingEffectsConfig =
                    PendingEffectsConfig(
                        policy = { EffectPolicy.Retained() },
                        listeners = listOf(gate),
                    ),
            ) {
                exceptionHandler(
                    ExceptionHandler {
                        errors.add(it)
                        if (it.message.orEmpty() == "old handler failed") failureReported.complete(Unit)
                    },
                )
            }

        suspend fun arrange(): Pair<MachineSnapshot<List<String>>, MachineSnapshot<List<String>>> {
            store.start()
            store.dispatch(Act.Latest("old"))
            sink("old")
            store.dispatch(Act.Sequential("queued"))
            store.dispatch(Act.Other)
            sink("other")
            val previous = store.state.first { it.commands.keys == setOf(CommandId(1), CommandId(2), CommandId(3)) }
            store.dispatch(Act.Pause)
            gate.awaitPaused()
            store.dispatch(Act.Latest("new"))
            val replacement = store.state.first { it.counters.commands == 4L }
            // The pause is still held; the new handler cannot have started and the old
            // handler is still able to return, throw, or send an output.
            assertFalse(work.getValue("new").sink.isCompleted)
            return previous to replacement
        }

        suspend fun sink(name: String): ResultSink<Act> = work.getValue(name).sink.await()

        fun finishOld(ending: Ending) {
            work.getValue("old").finish.complete(ending)
        }

        suspend fun observe(
            count: Int,
            matches: (MachineInput<Act>) -> Boolean,
        ): List<DecisionSeen> =
            buildList {
                while (size < count) {
                    val seen = outcomes.receive()
                    if (matches(seen.input)) add(seen)
                }
            }

        suspend fun close() {
            gate.open()
            store.closeAndJoin()
            scope.cancel()
            outcomes.close()
        }
    }

    /**
     * Two dedicated producer threads are released together only after the new
     * registration is committed. Both deliberately use the old captured sink.
     * The unrelated result is also produced on the pool and must remain valid.
     */
    private fun sendConcurrently(
        old: ResultSink<Act>,
        other: ResultSink<Act>,
    ) {
        val workers = checkNotNull(Executors.newFixedThreadPool(2))
        val ready = CountDownLatch(2)
        val go = CountDownLatch(1)
        try {
            val first: java.util.concurrent.Future<Unit> =
                checkNotNull(
                    workers.submit<Unit> {
                        ready.countDown()
                        check(go.await(10, TimeUnit.SECONDS))
                        old.result(Act.Found("obsolete-a"))
                    },
                )
            val second: java.util.concurrent.Future<Unit> =
                checkNotNull(
                    workers.submit<Unit> {
                        ready.countDown()
                        check(go.await(10, TimeUnit.SECONDS))
                        old.result(Act.Found("obsolete-b"))
                        other.result(Act.Found("unrelated"))
                    },
                )
            assertTrue(ready.await(10, TimeUnit.SECONDS))
            go.countDown()
            first.get(10, TimeUnit.SECONDS)
            second.get(10, TimeUnit.SECONDS)
        } finally {
            go.countDown()
            workers.shutdownNow()
        }
    }

    private suspend fun whileSchedulerPaused(ending: Ending) {
        val fixture = Fixture()
        try {
            val (before, replacement) = fixture.arrange()
            sendConcurrently(fixture.sink("old"), fixture.sink("other"))
            fixture.finishOld(ending)
            val decided =
                fixture.observe(4) { input ->
                    input is MachineInput.CommandResult || input is MachineInput.CommandCompleted || input is MachineInput.CommandFailed
                }
            // Both stale outputs and the old terminal input must be ignored, even though
            // the scheduler has not yet been allowed to revoke the old handler.
            val observedResults = decided.map { it.input }.filterIsInstance<MachineInput.CommandResult<Act>>()
            assertEquals(
                setOf(CommandId(1) to Act.Found("obsolete-a"), CommandId(1) to Act.Found("obsolete-b"), CommandId(3) to Act.Found("unrelated")),
                observedResults.map { it.command to it.action }.toSet(),
            )
            val terminal = decided.single { it.input !is MachineInput.CommandResult }.input
            when (ending) {
                Ending.Return -> assertEquals(CommandId(1), (terminal as MachineInput.CommandCompleted).command)
                Ending.Fail -> assertEquals(CommandId(1), (terminal as MachineInput.CommandFailed).command)
            }
            val committed = decided.filter { it.outcome == DecisionOutcome.Handled }
            assertEquals(1, committed.size)
            val other = committed.single().input
            assertEquals(CommandId(3), (other as MachineInput.CommandResult).command)
            assertTrue(decided.filter { it !== committed.single() }.all { it.outcome == DecisionOutcome.Ignored(IgnoreReason.StaleCommand) })
            assertEquals(before.activations, replacement.activations)
            assertEquals(setOf(CommandId(3), CommandId(4)), replacement.commands.keys)
            assertEquals(listOf("unrelated"), fixture.store.currentState.context)
            if (ending == Ending.Fail) fixture.failureReported.await()
            fixture.gate.open()
            val fresh = fixture.sink("new")
            // Cancellation messages are delayed until the gate opens. They are stale too.
            val abandoned = fixture.observe(2) { it is MachineInput.CommandAbandoned }
            assertEquals(setOf(CommandId(1), CommandId(2)), abandoned.map { (it.input as MachineInput.CommandAbandoned).command }.toSet())
            assertTrue(abandoned.all { it.outcome == DecisionOutcome.Ignored(IgnoreReason.StaleCommand) })
            fresh.result(Act.Found("fresh"))
            fixture.store.state.first { it.context == listOf("unrelated", "fresh") }
            assertEquals(setOf("old", "other", "new"), fixture.started.toSet())
            assertTrue(fixture.committed.all { values: List<String> -> values.none { it.startsWith("obsolete") || it.startsWith("failure:") } })
            assertEquals(if (ending == Ending.Fail) listOf("old handler failed") else emptyList(), fixture.errors.map { error: Throwable -> error.message.orEmpty() })
        } finally {
            fixture.close()
        }
    }

    @Test
    fun replacementRevokesOldResultAndCompletionBeforeRealExecutorCancellation() = runBlocking { withTimeout(15_000) { whileSchedulerPaused(Ending.Return) } }

    @Test
    fun replacementRevokesOldResultAndFailureBeforeRealExecutorCancellation() = runBlocking { withTimeout(15_000) { whileSchedulerPaused(Ending.Fail) } }

    @Test
    fun closeWhileTheReplacementIsCommittedButNotScheduledPreventsAnyLaterPublication() =
        runBlocking {
            withTimeout(15_000) {
                val fixture = Fixture()
                try {
                    val (_, replacement) = fixture.arrange()
                    fixture.store.close()
                    sendConcurrently(fixture.sink("old"), fixture.sink("other"))
                    fixture.finishOld(Ending.Return)
                    fixture.close()
                    assertEquals(Admission.Closed, fixture.store.admit(Act.Latest("new")))
                    assertEquals(replacement, fixture.store.currentState)
                    assertEquals(setOf("old", "other"), fixture.started.toSet())
                    assertTrue(
                        fixture.store.pendingEffects.pending
                            .isEmpty(),
                    )
                    assertTrue(fixture.errors.isEmpty())
                } finally {
                    fixture.close()
                }
            }
        }
}
