package actron.review

import actron.core.Action
import actron.core.Event
import actron.statechart.ActionMatcher
import actron.statechart.AtomicState
import actron.statechart.GuardCheck
import actron.statechart.GuardKey
import actron.statechart.StateChartDefinition
import actron.statechart.StateId
import actron.statechart.Transition
import actron.statechart.machine.DecisionOutcome
import actron.statechart.machine.DefinitionId
import actron.statechart.machine.DefinitionVersion
import actron.statechart.machine.ExplainedDecision
import actron.statechart.machine.IgnoreReason
import actron.statechart.machine.Machine
import actron.statechart.machine.MachineCounters
import actron.statechart.machine.MachineInput
import actron.statechart.machine.MachineTime
import actron.statechart.test.MachineCoverage
import actron.statechart.test.MachineScenario
import actron.statechart.test.behaviouralReviewArtifacts
import actron.statechart.test.behaviouralSnapshot
import actron.statechart.test.merge
import actron.statechart.test.scenarios
import kotlin.time.Duration.Companion.milliseconds

private data class SearchContext(
    val revision: Int,
)

private data class Found(
    val revision: Int,
) : Action

private val searching = StateId("searching")
private val success = StateId("success")
private val replyTime = MachineTime(350.milliseconds)
private val context = SearchContext(revision = 2)

private fun definition(accepts: (expected: Int, received: Int) -> Boolean): Machine<SearchContext, Action, Nothing, Event> =
    Machine(
        DefinitionId("search-guard-calibration"),
        // Identical metadata is deliberate: this fixture isolates a difference in the rule body.
        DefinitionVersion("fixture"),
        StateChartDefinition(
            searching,
            listOf(AtomicState(searching), AtomicState(success)),
            listOf(Transition(searching, success, ActionMatcher.of<Found>("found"), GuardKey("current-revision"))),
        ),
    ) {
        guard("current-revision") { snapshot, action -> accepts(snapshot.context.revision, (action as Found).revision) }
    }

private data class SearchObservation(
    val active: Set<StateId>,
    val context: SearchContext,
    val outcome: DecisionOutcome,
    val guards: List<GuardCheck>,
)

private fun ExplainedDecision<SearchContext, Nothing, Event>.observe(): SearchObservation {
    check(decision.outcome !is DecisionOutcome.Failed) { "Incomplete calibration: decision failed" }
    return SearchObservation(decision.snapshot.configuration.active, decision.snapshot.context, decision.outcome, explanation.guards.map { it.result })
}

private data class SearchRun(
    val observations: List<SearchObservation>,
    val activationIds: List<Long>,
    val coverage: MachineCoverage,
)

private fun Machine<SearchContext, Action, Nothing, Event>.recordSearch(scenario: MachineScenario<Action>): SearchRun {
    val trace = scenarios(context) {}.record(scenario)
    check(trace.failures.isEmpty() && trace.steps.size == scenario.inputs.size) { "Incomplete calibration: expected every input" }
    return SearchRun(
        trace.steps.map { it.explained.observe() },
        trace.steps.flatMap { step ->
            step.after.activations.values
                .map { it.value }
        },
        trace.coverage,
    )
}

private fun verifyAllocationControl(
    machine: Machine<SearchContext, Action, Nothing, Event>,
    scenario: MachineScenario<Action>,
    normal: SearchRun,
) {
    var snapshot = machine.initialSnapshot(context).copy(counters = MachineCounters(activations = 20))
    val shifted = scenario.inputs.map { input -> machine.decideExplained(snapshot, input).also { snapshot = it.decision.snapshot } }
    val shiftedIds =
        shifted.flatMap { frame ->
            frame.decision.snapshot.activations.values
                .map { it.value }
        }
    check(shiftedIds != normal.activationIds) { "Calibration did not change the allocation ids" }
    check(shifted.map { it.observe() } == normal.observations) { "Technical ids must not change the comparison" }
}

private data class CalibrationRow(
    val description: String,
    val before: MachineCoverage,
    val after: MachineCoverage,
)

private fun compareReply(
    before: Machine<SearchContext, Action, Nothing, Event>,
    after: Machine<SearchContext, Action, Nothing, Event>,
    reply: Found,
): CalibrationRow {
    val inputs = listOf(MachineInput.Start(MachineTime.Zero), MachineInput.Dispatch(reply, replyTime))
    val scenario = MachineScenario<Action>("found-revision-${reply.revision}", inputs)
    val old = before.recordSearch(scenario)
    val updated = after.recordSearch(scenario)
    verifyAllocationControl(after, scenario, updated)
    val first = old.observations.zip(updated.observations).indexOfFirst { (was, now) -> was != now }
    check(first == 1) { "The first difference must be Found, not Start" }
    val accepted = SearchObservation(setOf(success), context, DecisionOutcome.Handled, listOf(GuardCheck.Allowed))
    val rejected = SearchObservation(setOf(searching), context, DecisionOutcome.Ignored(IgnoreReason.NoTransition), listOf(GuardCheck.Rejected))
    val was = old.observations[first]
    val now = updated.observations[first]
    if (reply.revision == context.revision) {
        check(was == rejected && now == accepted)
    } else {
        check(was == accepted && now == rejected)
    }
    return CalibrationRow(
        "Step ${first + 1}, $replyTime, Found(revision=${reply.revision}): ${was.active.single().value} → ${now.active.single().value}; " +
            "current-revision: ${was.guards.single()} → ${now.guards.single()}",
        old.coverage,
        updated.coverage,
    )
}

/** Synthetic executable calibration, not a comparison of the PR and base binaries. */
internal fun guardComparisonCalibration(): String {
    val before = definition { expected, received -> expected != received }
    val after = definition { expected, received -> expected == received }
    val rows = listOf(Found(1), Found(2)).map { compareReply(before, after, it) }
    val beforeCoverage = rows.map { it.before }.reduce(MachineCoverage::merge)
    val afterCoverage = rows.map { it.after }.reduce(MachineCoverage::merge)
    check(beforeCoverage == afterCoverage) { "Calibration must have identical aggregate coverage" }
    val structural = behaviouralReviewArtifacts(before.behaviouralSnapshot(beforeCoverage), after.behaviouralSnapshot(afterCoverage))
    check(structural.getValue("behaviour.diff").lineSequence().none { it.startsWith("+") || it.startsWith("-") })
    return rows.joinToString("\n", postfix = "\n") { it.description } + "Different activation IDs: no behavioral difference.\n"
}
