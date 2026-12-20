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
import actron.statechart.Trigger
import actron.statechart.machine.DecisionOutcome
import actron.statechart.machine.DefinitionId
import actron.statechart.machine.DefinitionVersion
import actron.statechart.machine.Machine
import actron.statechart.machine.MachineInput
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

internal class CyclicExplorationFixture {
    data class Pulse(
        val value: Int,
    ) : Action

    private val loop = StateId("loop")
    val machine =
        Machine<Unit, Pulse, Nothing, Event>(
            DefinitionId("cyclic-oracle"),
            DefinitionVersion("1"),
            StateChartDefinition(loop, listOf(AtomicState(loop)), listOf(Transition(loop, loop, ActionMatcher.of<Pulse>("pulse")))),
        ) {}
    val generator = MachineInputGenerator<Unit, Pulse> { _, now -> listOf(MachineInput.Dispatch(Pulse(1), now), MachineInput.Dispatch(Pulse(2), now)) }

    fun probe(mode: ExplorationFrontierMode): ExplorationProbe<Unit, Pulse> =
        machine.probeExactExpansion(machine.initialSnapshot(Unit), generator, 4, 100, 1, mode) { Unit }
}

class BoundedExplorationOracleTest {
    @Test
    fun fullTraversalCountsEquivalentCyclicPrefixesBeforeOptimizing() {
        val fixture = CyclicExplorationFixture()
        val machine = fixture.machine
        val generator = fixture.generator
        val bounded = machine.explore(machine.initialSnapshot(Unit), generator, maxDepth = 4, maxDecisions = 100)
        bounded.assertSuccess()
        assertFalse(bounded.truncated)
        assertEquals(31, bounded.decisions, "Start plus 2 + 4 + 8 + 16 branches")
        assertEquals(1, bounded.coverage.transitions.covered.size)

        val full = fixture.probe(ExplorationFrontierMode.Exhaustive)
        val reduced = fixture.probe(ExplorationFrontierMode.ExactSnapshotExpansion)
        full.result.assertSuccess()
        reduced.result.assertSuccess()
        assertEquals(bounded, full.result)
        assertEquals(full.result.coverage, reduced.result.coverage)
        assertEquals(full.result.scenarios, reduced.result.scenarios)
        assertEquals(9, reduced.result.decisions)
        assertEquals(ExplorationFrontierMetrics(16, 0), full.frontier)
        assertEquals(ExplorationFrontierMetrics(1, 5), reduced.frontier)
        val replay = machine.scenarios(Unit) {}
        for (scenario in reduced.result.scenarios) replay.record(scenario).assertSuccess()

        val capped = machine.explore(machine.initialSnapshot(Unit), generator, maxDepth = 4, maxDecisions = 30)
        assertTrue(capped.truncated)
        assertEquals(30, capped.decisions)
    }

    private data class Request(
        val revision: Int,
    )

    private data class Begin(
        val revision: Int,
    ) : Action

    private data class Found(
        val revision: Int,
    ) : Action

    @Test
    fun equalShapeAndClockDoNotMakeDifferentRequestRevisionsEquivalent() {
        val idle = StateId("idle")
        val pending = StateId("pending")
        val complete = StateId("complete")
        val expiry = StateId("expiry")
        val machine =
            Machine<Request, Action, Request, Event>(
                DefinitionId("revision-oracle"),
                DefinitionVersion("1"),
                StateChartDefinition(
                    idle,
                    listOf(AtomicState(idle), AtomicState(pending), AtomicState(complete), AtomicState(expiry)),
                    listOf(
                        Transition(idle, pending, ActionMatcher.of<Begin>("begin"), effect = EffectKey("set-revision")),
                        Transition(pending, complete, ActionMatcher.of<Found>("found"), guard = GuardKey("same-revision")),
                        Transition(pending, expiry, Trigger.After(500.milliseconds)),
                    ),
                ),
            ) {
                effect("set-revision") { _, action -> Request((action as Begin).revision) }
                guard("same-revision") { snapshot, action -> snapshot.context.revision == (action as Found).revision }
                onEnter(pending) { command(context) }
            }
        val initial = Request(0)
        val generator =
            MachineInputGenerator<Request, Action> { state, now ->
                when {
                    state.isActive(idle) -> listOf(MachineInput.Dispatch(Begin(1), now), MachineInput.Dispatch(Begin(2), now))
                    state.isActive(pending) -> listOf(MachineInput.Dispatch(Found(1), now + 350.milliseconds))
                    else -> emptyList()
                }
            }.withTimers()
        val search = machine.explore(machine.initialSnapshot(initial), generator, maxDepth = 2)
        search.assertSuccess()
        val model = machine.scenarios(initial) {}
        val replies =
            search.scenarios
                .filter { (it.inputs.last() as? MachineInput.Dispatch<*>)?.action == Found(1) }
                .map { model.record(it).steps.last() }
                .associateBy { it.before.context.revision }
        assertEquals(setOf(1, 2), replies.keys)
        val current = replies.getValue(1)
        val stale = replies.getValue(2)
        assertEquals(current.input.now, stale.input.now)
        assertEquals(current.before.configuration, stale.before.configuration)
        assertEquals(current.before.timers, stale.before.timers)
        assertEquals(current.before.revision, stale.before.revision)
        assertEquals(DecisionOutcome.Handled, current.explained.decision.outcome)
        assertIs<DecisionOutcome.Ignored>(stale.explained.decision.outcome)
        assertEquals(stale.before, stale.after)
    }
}
