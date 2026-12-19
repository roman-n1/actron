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
import kotlin.test.assertNotEquals
import kotlin.time.Duration.Companion.milliseconds

class CoarseContextEqualityOracleTest {
    private class Request(
        val revision: Int,
    ) {
        // A deliberately coarse UI equality: immutable values can still be behaviorally different.
        override fun equals(other: Any?): Boolean = other is Request

        override fun hashCode(): Int = 0
    }

    private data class Begin(
        val revision: Int,
    ) : Action

    private data object Found : Action

    @Test
    fun pureExplorationStillNeedsAnExplicitBehaviorCompleteContextDiscriminator() {
        val idle = StateId("idle")
        val pending = StateId("pending")
        val complete = StateId("complete")
        val chart =
            StateChartDefinition(
                idle,
                listOf(AtomicState(idle), AtomicState(pending), AtomicState(complete)),
                listOf(
                    Transition(idle, pending, ActionMatcher.of<Begin>("begin"), effect = EffectKey("request")),
                    Transition(pending, complete, ActionMatcher.of<Found>("found"), guard = GuardKey("relevant")),
                ),
            )
        val machine =
            Machine<Request, Action, Nothing, Event>(DefinitionId("coarse-immutable-context"), DefinitionVersion("1"), chart) {
                effect("request") { _, action -> Request((action as Begin).revision) }
                guard("relevant") { snapshot, _ -> snapshot.context.revision == 1 }
            }
        val starting = machine.initialSnapshot(Request(0))
        val active = machine.decide(starting, MachineInput.Start(MachineTime.Zero)).snapshot
        val one = machine.decide(active, MachineInput.Dispatch(Begin(1), MachineTime.Zero)).snapshot
        val two = machine.decide(active, MachineInput.Dispatch(Begin(2), MachineTime.Zero)).snapshot
        assertEquals(one, two, "Snapshot equality hides the domain revision in this model")
        assertNotEquals(one.context.revision, two.context.revision)
        val reply = MachineInput.Dispatch(Found, MachineTime(350.milliseconds))
        assertEquals(DecisionOutcome.Handled, machine.decide(one, reply).outcome)
        assertIs<DecisionOutcome.Ignored>(machine.decide(two, reply).outcome)
        val inputs =
            MachineInputGenerator<Request, Action> { state, now ->
                when {
                    state.isActive(idle) -> listOf(MachineInput.Dispatch(Begin(1), now), MachineInput.Dispatch(Begin(2), now))
                    state.isActive(pending) -> listOf(reply)
                    else -> emptyList()
                }
            }

        fun probe(
            mode: ExplorationFrontierMode,
            key: (Request) -> Any,
        ) = machine.probeExactExpansion(starting, inputs, 2, 100, 100, mode, key).result.also { it.assertSuccess() }

        val full = probe(ExplorationFrontierMode.Exhaustive) { Unit }
        val naive = probe(ExplorationFrontierMode.ExactSnapshotExpansion) { Unit }
        val explicit = probe(ExplorationFrontierMode.ExactSnapshotExpansion) { it.revision }
        assertEquals(2, full.coverage.guards.covered.size)
        assertEquals(1, naive.coverage.guards.covered.size)
        assertEquals(full.coverage, explicit.coverage)
    }
}
