@file:OptIn(actron.core.InternalActronApi::class, kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package actron.statechart.machine

import actron.core.Action
import actron.core.Event
import actron.core.ExceptionHandler
import actron.core.StoreProbe
import actron.core.StoreTrace
import actron.observability.FailureDescriptor
import actron.statechart.ActionMatcher
import actron.statechart.AtomicState
import actron.statechart.StateChartDefinition
import actron.statechart.StateId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/** An executor whose owner ended must not accept inputs for a dead scheduler. */
class MachineStoreOwnerCancellationTest {
    private data object Ping : Action

    private data object Note : Event

    private val node = StateId("active")
    private val machine =
        Machine<Int, Ping, String, Note>(
            DefinitionId("owner-cancellation"),
            DefinitionVersion("1"),
            StateChartDefinition(node, listOf(AtomicState(node)), emptyList()),
        ) {
            onAction(node, ActionMatcher.of<Ping>("ping")) {
                context++
                command("work")
                event(Note)
            }
        }

    @Test
    fun aStoreConstructedAfterItsOwnerEndedNeverStarts() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val owner = SupervisorJob().apply { cancel() }
            val store = MachineStore(machine, 0, CommandHandler<String, Ping> { _, _ -> error("dead owner ran command") }, CoroutineScope(dispatcher + owner), coroutineContext = dispatcher)
            try {
                assertEquals(Admission.Closed, store.admit(Ping))
                assertEquals(Admission.Closed, store.feed(SourceId("external"), Ping))
                store.start()
                runCurrent()
                assertFalse(store.currentState.isStarted)
                assertFailsWith<IllegalStateException> { store.checkpoint() }
                val drained = launch { store.pendingEffects.subscribe().collect {} }
                runCurrent()
                assertTrue(drained.isCompleted)
                store.closeAndJoin()
                store.closeAndJoin()
            } finally {
                store.closeAndJoin()
            }
        }

    @Test
    fun cancellationBetweenTheClockAndAdmissionRejectsTheInput() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val owner = SupervisorJob()
            val clock =
                object : MachineClock {
                    override fun now(): MachineTime {
                        owner.cancel()
                        return MachineTime(Duration.ZERO)
                    }

                    override suspend fun delayUntil(deadline: MachineTime) = error("no timer expected")
                }
            val store = MachineStore(machine, 0, CommandHandler<String, Ping> { _, _ -> error("dead owner ran command") }, CoroutineScope(dispatcher + owner), clock, dispatcher)
            try {
                // Initial preflight sees an active owner; the clock ends it before admission.
                assertEquals(Admission.Closed, store.admit(Ping))
                runCurrent()
                assertFalse(store.currentState.isStarted)
            } finally {
                owner.cancel()
                store.closeAndJoin()
            }
        }

    @Test
    fun ownerCancellationDiscardsRetainedEffectsAndHeldAwaitersBeforeCommandCleanupFinishes() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val owner = SupervisorJob()
            val started = CompletableDeferred<Unit>()
            val cleaning = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val discarded = mutableListOf<Pair<EffectId, EffectDiscardReason>>()
            val store =
                MachineStore(
                    machine,
                    0,
                    CommandHandler<String, Ping> { _, _ ->
                        started.complete(Unit)
                        try {
                            awaitCancellation()
                        } finally {
                            withContext(NonCancellable) {
                                cleaning.complete(Unit)
                                release.await()
                            }
                        }
                    },
                    CoroutineScope(dispatcher + owner),
                    coroutineContext = dispatcher,
                    admission = AdmissionPolicy.Bounded(2),
                    pendingEffectsConfig =
                        PendingEffectsConfig(
                            { EffectPolicy.Retained() },
                            listeners =
                                listOf(
                                    object : EffectListener<Note> {
                                        override fun onDiscarded(
                                            id: EffectId,
                                            reason: EffectDiscardReason,
                                        ) {
                                            discarded += id to reason
                                        }
                                    },
                                ),
                        ),
                )
            val impl = store as MachineStoreImpl<Int, Ping, String, Note>
            val delivered = CompletableDeferred<Delivery<Note>>()
            val subscriber = backgroundScope.launch { store.pendingEffects.subscribe().collect { delivered.complete(it) } }
            try {
                store.start()
                assertEquals(Admission.Accepted, store.admit(Ping))
                runCurrent()
                assertTrue(started.isCompleted)
                val before = store.currentState
                val effect = delivered.await()
                assertEquals(1, before.context)
                assertEquals(listOf(effect.id), store.pendingEffects.pending.map { it.id })

                // A captured group cut holds accepted dispatchAndAwait until thaw or terminal close.
                impl.freeze()
                val waiting = async(start = CoroutineStart.UNDISPATCHED) { impl.dispatchAndAwait(Ping) }
                assertEquals(1, impl.heldInputs)
                assertFalse(waiting.isCompleted)
                owner.cancel()
                // No scheduler coroutine has been given a turn after cancellation yet.
                assertEquals(Admission.Closed, store.admit(Ping))
                assertEquals(Admission.Closed, store.feed(SourceId("external"), Ping))
                assertFailsWith<IllegalStateException> { impl.dispatchAndAwait(Ping) }
                runCurrent()
                assertTrue(cleaning.isCompleted)
                assertFalse(owner.isCompleted, "command cleanup is deliberately held")
                assertTrue(waiting.isCompleted, "accepted held dispatch settles on closure")
                waiting.await()
                assertEquals(0, impl.heldInputs)
                assertEquals(0, impl.pendingAdmissions)
                assertTrue(subscriber.isCompleted, "mailbox closes without waiting for user cleanup")
                assertEquals(emptyList(), store.pendingEffects.pending)
                assertEquals(listOf(effect.id to EffectDiscardReason.StoreClosed), discarded)
                assertFalse(effect.acknowledge())
                assertSame(before, store.currentState)
                assertFailsWith<IllegalStateException> { store.checkpoint() }

                val joined = async { store.closeAndJoin() }
                runCurrent()
                assertFalse(joined.isCompleted, "closeAndJoin still joins owned command cleanup")
                release.complete(Unit)
                joined.await()
                owner.join()
                store.closeAndJoin()
                assertEquals(listOf(effect.id to EffectDiscardReason.StoreClosed), discarded)
                assertSame(before, store.currentState)
            } finally {
                release.complete(Unit)
                owner.cancel()
                store.closeAndJoin()
                subscriber.cancel()
            }
        }

    @Test
    fun explicitStartWithoutDispatchOnlyStartsAnActiveOwner() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val active = SupervisorJob()
            val terminal = SupervisorJob()
            val handler = CommandHandler<String, Ping> { _, _ -> error("no command expected") }
            val live = MachineStore(machine, 0, handler, CoroutineScope(dispatcher + active), coroutineContext = Dispatchers.Unconfined)
            val stopped = MachineStore(machine, 0, handler, CoroutineScope(dispatcher + terminal), coroutineContext = Dispatchers.Unconfined)
            try {
                live.start()
                assertTrue(live.currentState.isStarted, "start alone must process the initial decision")
                terminal.cancel()
                stopped.start() // No executor actor has been allowed to observe cancellation yet.
                assertFalse(stopped.currentState.isStarted)
            } finally {
                active.cancel()
                terminal.cancel()
                live.close()
                stopped.close()
                runCurrent()
            }
        }

    @Test
    fun checkpointRejectsTerminalOwnerBeforeTheActorCanRunCleanup() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val owner = SupervisorJob()
            val store = MachineStore(machine, 0, CommandHandler<String, Ping> { _, _ -> error("no command expected") }, CoroutineScope(dispatcher + owner), coroutineContext = dispatcher)
            try {
                owner.cancel()
                val request = async(start = CoroutineStart.UNDISPATCHED) { assertFailsWith<IllegalStateException> { store.checkpoint() } }
                assertTrue(request.isCompleted, "closed checkpoint is refused without waiting for the actor")
                request.await()
            } finally {
                store.close()
                owner.cancel()
                runCurrent()
            }
        }

    @Test
    fun cancellationExceptionThrownByAnActiveCommandCommitsATypedFailure() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val owner = SupervisorJob()
            val boom = CancellationException("synthetic active failure")
            val committed = mutableListOf<MachineInput<Ping>>()
            val handled = mutableListOf<Throwable>()
            val reported = mutableListOf<StoreTrace.FailureReported>()
            val store =
                MachineStore(
                    machine,
                    0,
                    CommandHandler<String, Ping> { _, _ -> throw boom },
                    CoroutineScope(dispatcher + owner),
                    coroutineContext = dispatcher,
                    observers =
                        listOf(
                            object : DecisionObserver<Int, Ping, String, Note> {
                                override fun onCommitted(
                                    input: actron.core.InputAttribution,
                                    machineInput: MachineInput<Ping>,
                                    decision: Decision<Int, String, Note>,
                                ) {
                                    committed += machineInput
                                }
                            },
                        ),
                ) {
                    exceptionHandler(ExceptionHandler { handled += it })
                    probe(StoreProbe { if (it is StoreTrace.FailureReported) reported += it })
                }
            try {
                assertEquals(Admission.Accepted, store.admit(Ping))
                runCurrent()
                val failure = assertIs<MachineInput.CommandFailed>(committed.last())
                assertEquals(CommandId(1), failure.command)
                assertEquals(FailureDescriptor.of(boom), failure.failure)
                assertTrue(store.currentState.commands.isEmpty())
                assertEquals(1, committed.count { it is MachineInput.CommandFailed })
                assertEquals(1, handled.size, "the public handler sees the active cancellation failure once")
                assertEquals(1, reported.size, "the probe reports the active cancellation failure once")
                assertSame(boom, handled.single(), "the public handler sees the original exception")
                assertSame(boom, reported.single().error, "FailureReported contains the same exception")
            } finally {
                owner.cancel()
                store.close()
                runCurrent()
            }
        }

    @Test
    fun nestedRequestTimeoutIsNotConvertedToServiceResultAndIsReportedExactlyOnce() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val owner = SupervisorJob()
            val committed = mutableListOf<MachineInput<Ping>>()
            val handled = mutableListOf<Throwable>()
            val reported = mutableListOf<StoreTrace.FailureReported>()
            val handler =
                commandHandler<String, Ping>(
                    onFailure = { _, _ -> error("CancellationException must not be remapped as a service failure") },
                ) {
                    withTimeout(20.milliseconds) { awaitCancellation() }
                }
            val store =
                MachineStore(
                    machine,
                    0,
                    handler,
                    CoroutineScope(dispatcher + owner),
                    coroutineContext = dispatcher,
                    observers =
                        listOf(
                            object : DecisionObserver<Int, Ping, String, Note> {
                                override fun onCommitted(
                                    input: actron.core.InputAttribution,
                                    machineInput: MachineInput<Ping>,
                                    decision: Decision<Int, String, Note>,
                                ) {
                                    committed += machineInput
                                }
                            },
                        ),
                ) {
                    exceptionHandler(ExceptionHandler { handled += it })
                    probe(StoreProbe { if (it is StoreTrace.FailureReported) reported += it })
                }
            try {
                assertEquals(Admission.Accepted, store.admit(Ping))
                runCurrent()
                advanceTimeBy(19.milliseconds)
                runCurrent()
                assertTrue(handled.isEmpty() && reported.isEmpty())
                assertTrue(committed.none { it is MachineInput.CommandFailed })

                advanceTimeBy(1.milliseconds)
                runCurrent()
                val failure = committed.filterIsInstance<MachineInput.CommandFailed>().single()
                assertEquals(CommandId(1), failure.command)
                assertEquals(1, handled.size, "the public handler sees the nested timeout once")
                assertEquals(1, reported.size, "the probe reports the nested timeout once")
                val cause = assertIs<CancellationException>(handled.single())
                assertSame(cause, reported.single().error)
                assertEquals(FailureDescriptor.of(cause), failure.failure)
                assertTrue(store.currentState.commands.isEmpty())
            } finally {
                owner.cancel()
                store.close()
                runCurrent()
            }
        }

    @Test
    fun ownerCancellationDoesNotBecomeAReportedCommandFailure() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val owner = SupervisorJob()
            val started = CompletableDeferred<Unit>()
            val committed = mutableListOf<MachineInput<Ping>>()
            val handled = mutableListOf<Throwable>()
            val reported = mutableListOf<StoreTrace.FailureReported>()
            val store =
                MachineStore(
                    machine,
                    0,
                    CommandHandler<String, Ping> { _, _ ->
                        started.complete(Unit)
                        awaitCancellation()
                    },
                    CoroutineScope(dispatcher + owner),
                    coroutineContext = dispatcher,
                    observers =
                        listOf(
                            object : DecisionObserver<Int, Ping, String, Note> {
                                override fun onCommitted(
                                    input: actron.core.InputAttribution,
                                    machineInput: MachineInput<Ping>,
                                    decision: Decision<Int, String, Note>,
                                ) {
                                    committed += machineInput
                                }
                            },
                        ),
                ) {
                    exceptionHandler(ExceptionHandler { handled += it })
                    probe(StoreProbe { if (it is StoreTrace.FailureReported) reported += it })
                }
            try {
                assertEquals(Admission.Accepted, store.admit(Ping))
                runCurrent()
                assertTrue(started.isCompleted)
                owner.cancel()
                runCurrent()
                assertTrue(committed.none { it is MachineInput.CommandFailed })
                assertTrue(handled.isEmpty())
                assertTrue(reported.isEmpty())
            } finally {
                owner.cancel()
                store.close()
                runCurrent()
            }
        }
}
