package actron.statechart.test

import actron.core.Action
import actron.core.Event
import actron.statechart.ActionMatcher
import actron.statechart.AtomicState
import actron.statechart.EffectKey
import actron.statechart.GuardKey
import actron.statechart.StateChartDefinition
import actron.statechart.StateId
import actron.statechart.Transition
import actron.statechart.machine.DecisionOutcome
import actron.statechart.machine.DefinitionId
import actron.statechart.machine.DefinitionVersion
import actron.statechart.machine.Machine
import actron.statechart.machine.MachineInput
import actron.statechart.machine.MachineTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Duration.Companion.milliseconds

class FiniteModelAuditMachineTest {
    private data class Begin(
        val revision: Int,
    ) : Action

    private data class Found(
        val revision: Int,
    ) : Action

    private val idle = StateId("idle")
    private val loading = StateId("loading")
    private val done = StateId("done")
    private val machine =
        Machine<Int, Action, Nothing, Event>(
            DefinitionId("finite-revision-contract"),
            DefinitionVersion("1"),
            StateChartDefinition(
                idle,
                listOf(AtomicState(idle), AtomicState(loading), AtomicState(done)),
                listOf(
                    Transition(idle, loading, ActionMatcher.of<Begin>("begin"), effect = EffectKey("revision")),
                    Transition(loading, done, ActionMatcher.of<Found>("found"), guard = GuardKey("same-revision")),
                ),
            ),
        ) {
            effect("revision") { _, action -> (action as Begin).revision }
            guard("same-revision") { snapshot, action -> snapshot.context == (action as Found).revision }
        }

    @Test
    fun finiteAuditUsesRealDecisionRowsAndReplaysTheDistinguishingInput() {
        val now = MachineTime.Zero + 350.milliseconds
        val initial = machine.decide(machine.initialSnapshot(0), MachineInput.Start(MachineTime.Zero)).snapshot
        val one = machine.decide(initial, MachineInput.Dispatch(Begin(1), now)).snapshot
        val two = machine.decide(initial, MachineInput.Dispatch(Begin(2), now)).snapshot
        val completeOne = machine.decide(one, MachineInput.Dispatch(Found(1), now)).snapshot
        val completeTwo = machine.decide(two, MachineInput.Dispatch(Found(2), now)).snapshot
        val alphabet = listOf<Action>(Begin(1), Begin(2), Found(1), Found(2))
        val snapshots = listOf(initial, one, two, completeOne, completeTwo)
        val states = snapshots.map { FiniteModelState(it, it.configuration) }
        val rows =
            snapshots.flatMap { snapshot ->
                alphabet.map { action ->
                    val decision = machine.decide(snapshot, MachineInput.Dispatch(action, now))
                    // This deliberately effect-free fixture has no command/event/timer output.
                    // The declared contract is active configuration and actual handled/ignored outcome.
                    FiniteModelTransition(snapshot, action, decision.snapshot, decision.outcome)
                }
            }

        val audit = auditFiniteModel(states, alphabet, listOf(initial), rows)
        assertEquals(snapshots, audit.reachable)
        assertEquals(one.configuration, two.configuration)
        assertEquals(FiniteModelPath(initial, listOf<Action>(Begin(1))), audit.reachablePaths.getValue(one))
        assertEquals(FiniteModelPath(initial, listOf<Action>(Begin(2))), audit.reachablePaths.getValue(two))
        val witness = assertIs<FiniteStateComparison.Distinguished<Action>>(audit.compare(one, two))
        assertEquals(listOf<Action>(Found(1)), witness.inputs)
        assertEquals(FiniteDifference.StepObservation, witness.difference)
        assertEquals(DecisionOutcome.Handled, machine.decide(one, MachineInput.Dispatch(witness.inputs.single(), now)).outcome)
        assertIs<DecisionOutcome.Ignored>(machine.decide(two, MachineInput.Dispatch(witness.inputs.single(), now)).outcome)
    }
}
