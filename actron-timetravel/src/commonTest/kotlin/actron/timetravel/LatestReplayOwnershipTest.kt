package actron.timetravel

import actron.core.Action
import actron.core.Event
import actron.core.InputAttribution
import actron.statechart.ActionMatcher
import actron.statechart.AtomicState
import actron.statechart.StateChartDefinition
import actron.statechart.StateId
import actron.statechart.Transition
import actron.statechart.Trigger
import actron.statechart.machine.AbandonReason
import actron.statechart.machine.CommandId
import actron.statechart.machine.ConcurrencyPolicy
import actron.statechart.machine.DecisionOutcome
import actron.statechart.machine.DefinitionId
import actron.statechart.machine.DefinitionVersion
import actron.statechart.machine.IgnoreReason
import actron.statechart.machine.LaneId
import actron.statechart.machine.Machine
import actron.statechart.machine.MachineInput
import actron.statechart.machine.MachineTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class LatestReplayOwnershipTest {
    private sealed interface Act : Action {
        data class Load(
            val query: String,
        ) : Act

        data class Found(
            val text: String,
        ) : Act
    }

    private val active = StateId("Active")
    private val machine =
        Machine<String, Act, String, Event>(
            DefinitionId("latest-replay"),
            DefinitionVersion("1"),
            StateChartDefinition(
                active,
                listOf(AtomicState(active)),
                listOf(Transition(active, active, Trigger.After(10.seconds))),
            ),
        ) {
            onAction(active, ActionMatcher.of<Act.Load>("load")) {
                command((action as Act.Load).query, LaneId("search"), ConcurrencyPolicy.Latest)
            }
            onAction(active, ActionMatcher.of<Act.Found>("found")) { context = (action as Act.Found).text }
        }

    private fun recording(): Recording<String, Act, String, Event> {
        val recorder = MachineRecorder(machine, "initial")
        var snapshot = machine.initialSnapshot("initial")
        val inputs =
            listOf(
                MachineInput.Start(MachineTime.Zero),
                MachineInput.Dispatch(Act.Load("same"), MachineTime(1.seconds)),
                MachineInput.Dispatch(Act.Load("same"), MachineTime(2.seconds)),
                MachineInput.CommandResult(CommandId(1), Act.Found("obsolete"), MachineTime(3.seconds)),
                MachineInput.CommandCompleted(CommandId(1), MachineTime(4.seconds)),
            )
        for (input in inputs) {
            val decision = machine.decide(snapshot, input)
            when (val outcome = decision.outcome) {
                DecisionOutcome.Handled -> recorder.onCommitted(InputAttribution.Unattributed, input, decision)
                is DecisionOutcome.Ignored -> recorder.onIgnored(InputAttribution.Unattributed, input, outcome.reason)
                is DecisionOutcome.Failed -> error(outcome.failure.toString())
            }
            snapshot = decision.snapshot
        }
        return recorder.recording()
    }

    @Test
    fun replacingAnAwaitingCommandDoesNotLeaveARevokedOwnerInBranchCheckpoint() {
        val recording = recording()
        val session = ReplaySession(machine, recording)
        session.seek(2)
        val before = session.checkpoint
        val branch = session.branch()
        branch.dispatch(Act.Load("same"))
        assertEquals(before.now, branch.now)
        assertEquals(before.snapshot.activations, branch.snapshot.activations)
        assertEquals(listOf(CommandId(2)), branch.awaiting.map { it.id })
        assertEquals(setOf(CommandId(2)), branch.checkpoint.registrations.keys)
        assertTrue(branch.checkpoint.ending.isEmpty())
        assertEquals(DecisionOutcome.Ignored(IgnoreReason.StaleCommand), branch.history.last().outcome)
        assertFailsWith<IllegalArgumentException> { branch.answer(CommandId(1), Act.Found("obsolete")) }
        assertEquals(before.snapshot.timers, branch.snapshot.timers)
        assertEquals(before, session.checkpoint, "A new branch cannot change the recording")
    }

    @Test
    fun historicalCheckpointWithAnUndeliveredAbandonmentRetainsItsRecordedOwner() {
        val recording = recording()
        val before = recording.checkpointAt(2)
        val replacement = assertIs<RecordedStep.Committed<String, Act, String, Event>>(recording.steps[2])
        // Historical shape: Latest left the old owner in the committed snapshot until
        // a separate accepted Abandoned input. Keep the historical checkpoint, not a
        // fresh reinterpretation of that snapshot with the new decision semantics.
        val oldSnapshot = replacement.decision.snapshot.copy(commands = before.snapshot.commands + replacement.decision.snapshot.commands)
        val historicalReplacement = replacement.copy(decision = replacement.decision.copy(snapshot = oldSnapshot))
        val historicalCheckpoint = before.carriedPast(historicalReplacement)
        assertEquals(setOf(CommandId(1)), historicalCheckpoint.ending.keys)
        assertEquals(setOf(CommandId(1), CommandId(2)), historicalCheckpoint.registrations.keys)
        val abandonment = MachineInput.CommandAbandoned(CommandId(1), AbandonReason.Superseded, historicalCheckpoint.now)
        val decision = machine.decide(oldSnapshot, abandonment)
        assertTrue(decision.isHandled)
        val history = Recording(machine.id, machine.version, before, listOf(historicalReplacement, RecordedStep.Committed(abandonment, decision)))
        assertEquals(historicalCheckpoint, history.checkpointAt(1))
        assertTrue(history.checkpointAt(2).ending.isEmpty())
        assertEquals(setOf(CommandId(2)), history.checkpointAt(2).registrations.keys)
    }

    @Test
    fun recordedStaleAnswerCannotBecomeFreshWhenRetryUsesAnEqualCommand() {
        val recording = recording()
        val checkpoint = recording.checkpointAt(3)
        assertEquals(setOf(CommandId(2)), checkpoint.registrations.keys)
        assertTrue(checkpoint.ending.isEmpty())
        assertEquals(MachineTime(2.seconds), checkpoint.now)
        val final = recording.checkpointAt(recording.length)
        assertEquals(MachineTime(4.seconds), final.now)
        assertEquals(checkpoint.snapshot, final.snapshot)
        assertTrue(recording.steps.drop(3).all { it is RecordedStep.Ignored && it.reason == IgnoreReason.StaleCommand })
        val session = ReplaySession(machine, recording)
        assertFalse(session.verify { error(it.describe()) })
        session.seek(3)
        val branch = session.branch()
        assertTrue(branch.reuseRecordedAnswers(CommandId(1)).isEmpty(), "Revoked commands cannot be reused")
        assertTrue(branch.reuseRecordedAnswers(CommandId(2)).isEmpty(), "There is no recorded owned answer to this equal command")
        assertEquals(checkpoint, branch.checkpoint)
        assertTrue(branch.history.isEmpty())
        branch.answer(CommandId(2), Act.Found("fresh"))
        branch.complete(CommandId(2))
        assertEquals("fresh", branch.snapshot.context)
        assertTrue(branch.awaiting.isEmpty())
        assertEquals(checkpoint.now, branch.now)
        assertEquals(checkpoint.snapshot.timers, branch.snapshot.timers)
        assertEquals(checkpoint, session.checkpoint)
    }
}
