@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package actron.statechart.machine

import actron.core.Action
import actron.core.Event
import actron.core.InputAttribution
import actron.observability.FailureDescriptor
import actron.statechart.ActionMatcher
import actron.statechart.AtomicState
import actron.statechart.StateChartDefinition
import actron.statechart.StateId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Registered commands never started by a canceled actor remain observable as abandoned. */
class SchedulerCloseDiagnosticTest {
    private data object Ping : Action

    private data object Note : Event

    private val node = StateId("active")
    private val machine =
        Machine<Int, Ping, String, Note>(
            DefinitionId("never-started-scheduler"),
            DefinitionVersion("1"),
            StateChartDefinition(node, listOf(AtomicState(node)), emptyList()),
        ) {
            onAction(node, ActionMatcher.of<Ping>("ping")) {
                context++
                command("first")
                command("second")
            }
        }

    @Test
    fun explicitCloseReportsCommandsCommittedBeforeActorStarts() = checkClose(cancelOwner = false)

    @Test
    fun ownerCancellationReportsCommandsCommittedBeforeActorStarts() = checkClose(cancelOwner = true)

    private fun checkClose(cancelOwner: Boolean) =
        runTest {
            val owner = SupervisorJob()
            val started = mutableListOf<String>()
            val notices = mutableListOf<Pair<List<CommandId>, List<CommandId>>>()
            val observer =
                object : DecisionObserver<Int, Ping, String, Note> {
                    override fun onClosed(
                        queued: List<CommandId>,
                        running: List<CommandId>,
                    ) {
                        notices += queued to running
                    }
                }
            val store =
                MachineStore(
                    machine,
                    0,
                    CommandHandler<String, Ping> { envelope, _ -> started += envelope.command },
                    CoroutineScope(StandardTestDispatcher(testScheduler) + owner),
                    coroutineContext = Dispatchers.Unconfined,
                    observers = listOf(observer),
                )
            try {
                // Core processing is immediate; the separate scheduler actor has not been run.
                assertEquals(Admission.Accepted, store.admit(Ping))
                assertEquals(1, store.currentState.context)
                assertEquals(
                    listOf(CommandId(1), CommandId(2)),
                    store.currentState.commands.keys
                        .toList(),
                )
                assertEquals(emptyList(), started)
                // Interleave a non-Apply message between two committed decisions. Closure
                // must fail the request and report every queued registration in FIFO order.
                val checkpoint = async(start = CoroutineStart.UNDISPATCHED) { assertFailsWith<IllegalStateException> { store.checkpoint() } }
                assertFalse(checkpoint.isCompleted)
                assertEquals(Admission.Accepted, store.admit(Ping))
                assertEquals(2, store.currentState.context)
                val registrations = listOf(CommandId(1), CommandId(2), CommandId(3), CommandId(4))
                assertEquals(
                    registrations,
                    store.currentState.commands.keys
                        .toList(),
                )
                assertEquals(emptyList(), started)
                if (cancelOwner) owner.cancel() else store.close()
                runCurrent()
                assertTrue(checkpoint.isCompleted)
                assertEquals("[Actron] The MachineStore is closed; no checkpoint", checkpoint.await().message)
                store.closeAndJoin()
                assertEquals(emptyList(), started)
                assertEquals(listOf(registrations to emptyList()), notices)
                store.closeAndJoin()
                assertEquals(1, notices.size)
            } finally {
                store.closeAndJoin()
                owner.cancel()
            }
        }

    @Test
    fun enteredActorReportsRunningCommandsExactlyOnce() = checkEnteredClose(withWork = true)

    @Test
    fun enteredActorWithNoCommandsDoesNotEmitAnAbandonmentNotice() = checkEnteredClose(withWork = false)

    private fun checkEnteredClose(withWork: Boolean) =
        runTest {
            val owner = SupervisorJob()
            val started = mutableListOf<String>()
            val notices = mutableListOf<Pair<List<CommandId>, List<CommandId>>>()
            val observer =
                object : DecisionObserver<Int, Ping, String, Note> {
                    override fun onClosed(
                        queued: List<CommandId>,
                        running: List<CommandId>,
                    ) {
                        notices += queued to running
                    }
                }
            val store =
                MachineStore(
                    machine,
                    0,
                    CommandHandler<String, Ping> { envelope, _ ->
                        started += envelope.command
                        awaitCancellation()
                    },
                    CoroutineScope(StandardTestDispatcher(testScheduler) + owner),
                    coroutineContext = Dispatchers.Unconfined,
                    observers = listOf(observer),
                )
            try {
                store.start()
                runCurrent() // The scheduler actor has entered and is waiting on its channel.
                if (withWork) {
                    assertEquals(Admission.Accepted, store.admit(Ping))
                    runCurrent()
                    assertEquals(listOf("first", "second"), started)
                }
                val running =
                    store.currentState.commands.keys
                        .toList()
                owner.cancel()
                runCurrent()
                store.close()
                runCurrent()
                val expected = if (withWork) listOf(emptyList<CommandId>() to running) else emptyList()
                assertEquals(expected, notices)
                store.close()
                runCurrent()
                assertEquals(expected, notices)
            } finally {
                owner.cancel()
                store.close()
                runCurrent()
            }
        }

    @Test
    fun activeCommandCancellationExceptionFeedsFailureAndReportsItToTheAdapter() =
        runTest {
            val owner = SupervisorJob()
            val scope = CoroutineScope(StandardTestDispatcher(testScheduler) + owner)
            val boom = CancellationException("synthetic active failure")
            val inputs = mutableListOf<MachineInput<Ping>>()
            val reported = mutableListOf<Throwable>()
            val initial = machine.initialSnapshot(0)
            val mailbox = MailboxImpl<Note>(PendingEffectsConfig(), scope) { reported += it }
            val scheduler =
                CommandScheduler<Int, Ping, String, Note>(
                    scope,
                    initial,
                    CommandHandler { _, _ -> throw boom },
                    MachineClock.monotonic(testScheduler.timeSource),
                    mailbox,
                    feed = { inputs += it },
                    report = { reported += it },
                )
            try {
                val started = machine.decide(initial, MachineInput.Start(MachineTime.Zero))
                scheduler.apply(started, InputAttribution.Unattributed)
                scheduler.apply(machine.decide(started.snapshot, MachineInput.Dispatch(Ping, MachineTime.Zero)), InputAttribution.Unattributed)
                runCurrent()
                assertEquals(2, inputs.size)
                val failures = inputs.map { assertIs<MachineInput.CommandFailed>(it) }
                assertEquals(listOf(CommandId(1), CommandId(2)), failures.map { it.command })
                assertTrue(failures.all { it.failure == FailureDescriptor.of(boom) })
                assertEquals(listOf<Throwable>(boom, boom), reported)
            } finally {
                scheduler.close()
                mailbox.close()
                owner.cancel()
                runCurrent()
            }
        }
}
