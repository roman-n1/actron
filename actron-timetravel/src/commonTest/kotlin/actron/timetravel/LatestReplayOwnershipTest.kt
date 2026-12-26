package actron.timetravel

import actron.core.Action
import actron.core.Event
import actron.core.InputAttribution
import actron.observability.FailureDescriptor
import actron.statechart.ActionMatcher
import actron.statechart.AtomicState
import actron.statechart.StateChartDefinition
import actron.statechart.StateId
import actron.statechart.Transition
import actron.statechart.Trigger
import actron.statechart.machine.AbandonReason
import actron.statechart.machine.CommandFailure
import actron.statechart.machine.CommandId
import actron.statechart.machine.ConcurrencyPolicy
import actron.statechart.machine.DecisionOutcome
import actron.statechart.machine.DefinitionId
import actron.statechart.machine.DefinitionVersion
import actron.statechart.machine.ExecutorCheckpoint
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

    private fun recording(): Recording<String, Act, String, Event> =
        record(
            machine,
            listOf(
                MachineInput.Start(MachineTime.Zero),
                MachineInput.Dispatch(Act.Load("same"), MachineTime(1.seconds)),
                MachineInput.Dispatch(Act.Load("same"), MachineTime(2.seconds)),
                MachineInput.CommandResult(CommandId(1), Act.Found("obsolete"), MachineTime(3.seconds)),
                MachineInput.CommandCompleted(CommandId(1), MachineTime(4.seconds)),
            ),
        )

    private fun record(
        definition: Machine<String, Act, String, Event>,
        inputs: List<MachineInput<Act>>,
    ): Recording<String, Act, String, Event> {
        val recorder = MachineRecorder(definition, "initial")
        var snapshot = definition.initialSnapshot("initial")
        for (input in inputs) {
            val decision = definition.decide(snapshot, input)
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

    @Test
    fun onlyTheMatchingRecordedOwnerContributesItsCompletionOrFailure() {
        val terminals =
            Machine<String, Act, String, Event>(
                DefinitionId("recorded-terminals"),
                DefinitionVersion("1"),
                StateChartDefinition(active, listOf(AtomicState(active)), emptyList()),
            ) {
                onAction(active, ActionMatcher.of<Act.Load>("load")) { command((action as Act.Load).query) }
                onAction(active, ActionMatcher.of<Act.Found>("found")) { context = (action as Act.Found).text }
                onAction(active, ActionMatcher.of<CommandFailure>("failure")) {
                    val failed = action as CommandFailure
                    context = "${failed.command.value}:${failed.failure.typeLabel}"
                }
            }
        val recorded =
            record(
                terminals,
                listOf(
                    MachineInput.Start(MachineTime.Zero),
                    MachineInput.Dispatch(Act.Load("done"), MachineTime(1.seconds)),
                    MachineInput.Dispatch(Act.Load("failed"), MachineTime(2.seconds)),
                    MachineInput.CommandResult(CommandId(1), Act.Found("value"), MachineTime(3.seconds)),
                    MachineInput.CommandCompleted(CommandId(1), MachineTime(4.seconds)),
                    MachineInput.CommandFailed(CommandId(2), FailureDescriptor("SyntheticFailure"), MachineTime(5.seconds)),
                ),
            )
        assertTrue(recorded.steps.all { it is RecordedStep.Committed }, "both terminal inputs were owned")
        val session = ReplaySession(terminals, recorded)
        session.seek(recorded.length)
        val before = session.checkpoint
        val branch = session.branch()

        branch.dispatch(Act.Load("done"))
        val completed = branch.awaiting.single().id
        assertEquals(CommandId(3), completed)
        val completion = branch.reuseRecordedAnswers(completed)
        assertEquals(listOf("value", "value"), completion.map { it.snapshot.context })
        assertTrue(completion.all { it.isHandled })
        assertTrue(branch.awaiting.isEmpty(), "the matching completion ends the new owner")

        branch.dispatch(Act.Load("failed"))
        val failed = branch.awaiting.single().id
        assertEquals(CommandId(4), failed)
        val failure = branch.reuseRecordedAnswers(failed)
        assertEquals(1, failure.size, "an unrelated completion must not be remapped")
        assertTrue(failure.single().isHandled)
        assertEquals("4:SyntheticFailure", branch.snapshot.context)
        assertTrue(branch.awaiting.isEmpty())
        assertEquals(before.now, branch.now)
        assertEquals(before, session.checkpoint)
    }

    @Test
    fun ownedAbandonmentRejectedByAnInvariantStillHasItsEndingRegistration() {
        val guarded =
            Machine<Int, Act, String, Event>(
                DefinitionId("dropped-owner-invariant"),
                DefinitionVersion("1"),
                StateChartDefinition(active, listOf(AtomicState(active)), emptyList()),
            ) {
                onAction(active, ActionMatcher.of<Act.Load>("load")) {
                    context++
                    command((action as Act.Load).query, LaneId("busy"), ConcurrencyPolicy.DropIfRunning)
                }
                // Synthetic fault: the second registration is valid, but deregistering it
                // would violate the configured invariant. The failed decision must roll back.
                invariant("two registrations while requested") { it.context < 2 || it.commands.size >= 2 }
                enforceInvariants()
            }
        val start = guarded.decide(guarded.initialSnapshot(0), MachineInput.Start(MachineTime.Zero))
        assertTrue(start.isHandled)
        val branch = Branch(guarded, ExecutorCheckpoint(start.snapshot, MachineTime.Zero))

        assertTrue(branch.dispatch(Act.Load("running")).isHandled)
        val second = branch.dispatch(Act.Load("dropped"))
        assertTrue(second.isHandled)
        assertIs<DecisionOutcome.Failed>(branch.history.last().outcome)
        assertEquals(second.snapshot, branch.snapshot, "the attempted abandonment did not commit")
        assertEquals(setOf(CommandId(1), CommandId(2)), branch.snapshot.commands.keys)
        assertEquals(setOf(CommandId(1)), branch.checkpoint.lanes.running.keys)
        assertEquals(setOf(CommandId(2)), branch.checkpoint.ending.keys)
        assertEquals(branch.snapshot.commands.keys, branch.checkpoint.registrations.keys)
        assertEquals(listOf("running", "dropped"), branch.awaiting.map { it.command })
    }
}
