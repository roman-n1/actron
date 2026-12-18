package actron.example.weather

import actron.example.weather.feature.cities.presentation.CitySearchAction
import actron.example.weather.feature.cities.presentation.CitySearchEvent
import actron.example.weather.feature.cities.presentation.CitySearchMachine
import actron.example.weather.feature.cities.presentation.CitySearchState
import actron.statechart.StateId
import actron.statechart.Trigger
import actron.statechart.machine.DefinitionId
import actron.statechart.machine.DefinitionVersion
import actron.statechart.machine.Machine
import actron.statechart.machine.MachineInput
import actron.statechart.machine.TransitionId
import actron.statechart.test.CoverageRequirements
import actron.statechart.test.CoverageTarget
import actron.statechart.test.ScenarioModel
import actron.statechart.test.ScenarioStep
import actron.statechart.test.ScenarioTrace
import actron.statechart.test.scenarios

/** The finite action domain for this synthetic, offline example, not a proof over all payloads. */
internal enum class FailureDomain { CurrentRevision, Omitted }

internal sealed interface RetrySearchResult {
    data class Witness(
        val edge: TransitionId,
        val trace: ScenarioTrace<CitySearchState, CitySearchAction, Unit, CitySearchEvent>,
    ) : RetrySearchResult

    data object MissingFailurePayload : RetrySearchResult

    data object DecisionBudgetExhausted : RetrySearchResult

    data object NotFoundWithinDepth : RetrySearchResult
}

private const val RETRY_GOAL = "city-search-v19-error-retry"

internal fun findCitySearchRetry(
    failure: FailureDomain = FailureDomain.CurrentRevision,
    maxDepth: Int = 7,
    maxDecisions: Int = 100,
): RetrySearchResult {
    val model = citySearchRetryModel(failure)
    val retry = retryEdge(model.machine)
    val generated = model.generate(CoverageTarget.Custom(CoverageRequirements(transitions = setOf(retry))), maxDepth, maxDecisions)
    check(generated.exploration.failures.isEmpty()) { "City Search failed during graph exploration: ${generated.exploration.failures}" }
    if (RETRY_GOAL in generated.witnesses) {
        return RetrySearchResult.Witness(retry, model.record(generated.witnesses.getValue(RETRY_GOAL)).also { it.assertSuccess() })
    }
    return when {
        generated.exploration.truncated -> RetrySearchResult.DecisionBudgetExhausted

        failure == FailureDomain.Omitted &&
            StateId("Loading") in generated.exploration.coverage.states.covered -> RetrySearchResult.MissingFailurePayload

        else -> RetrySearchResult.NotFoundWithinDepth
    }
}

internal fun citySearchRetryModel(
    failure: FailureDomain = FailureDomain.CurrentRevision,
): ScenarioModel<CitySearchState, CitySearchAction, Unit, CitySearchEvent> {
    val machine = CitySearchMachine.create { error("Offline graph exploration must not call the repository") }
    val retry = retryEdge(machine)
    return machine.scenarios(CitySearchState.Idle()) {
        actions { snapshot ->
            when (val state = snapshot.context) {
                is CitySearchState.Idle -> {
                    listOf(CitySearchAction.ChangeQuery("Paris"))
                }

                is CitySearchState.Loading -> {
                    // Weather dispatches this from onEnter; it is not a typed command reply.
                    if (failure == FailureDomain.CurrentRevision) {
                        listOf(CitySearchAction.Failed(state.revision, "Synthetic offline loss"))
                    } else {
                        emptyList()
                    }
                }

                is CitySearchState.Error -> {
                    listOf(CitySearchAction.Retry, CitySearchAction.ChangeQuery("Paris"))
                }

                else -> {
                    emptyList()
                }
            }
        }
        goal(RETRY_GOAL) { steps -> followsRetryTimer(steps, retry) }
    }
}

private fun followsRetryTimer(
    steps: List<ScenarioStep<CitySearchState, CitySearchAction, Unit, CitySearchEvent>>,
    edge: TransitionId,
): Boolean {
    if (steps.size < 2) return false
    val retry = steps[steps.lastIndex - 1]
    val next = steps.last()
    return edge in retry.explained.decision.transitions &&
        retry.after.context is CitySearchState.Debouncing &&
        next.input is MachineInput.TimerFired &&
        next.after.context is CitySearchState.Loading
}

private fun retryEdge(machine: Machine<CitySearchState, CitySearchAction, Unit, CitySearchEvent>): TransitionId {
    require(machine.id == DefinitionId("city-search") && machine.version == DefinitionVersion("19")) {
        "The selected Retry edge belongs to City Search definition version 19"
    }
    return TransitionId(
        machine.chart.transitions
            .withIndex()
            .single { (_, edge) ->
                val trigger = edge.trigger
                edge.source.value == "Error" &&
                    edge.target.value == "QueryChanged" &&
                    trigger is Trigger.OnAction &&
                    trigger.matcher.matches(CitySearchAction.Retry)
            }.index,
    )
}

internal fun renderCitySearchRetryKotlin(witness: RetrySearchResult.Witness): String =
    renderSearchKotlinFixture {
        appendLine("// Generated offline fixture: City Search v19, exact Retry edge, virtual timers.")
        appendLine("internal fun generatedCitySearchRetry(): List<MachineInput<CitySearchAction>> =")
        appendSearchInputList(witness.trace.scenario.inputs, indent = "    ")
    }
