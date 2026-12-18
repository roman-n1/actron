package actron.example.weather

import actron.example.weather.app.debug.WeatherRecording
import actron.example.weather.feature.cities.presentation.CitySearchAction
import actron.example.weather.feature.cities.presentation.CitySearchState
import actron.statechart.GuardCheck
import actron.statechart.machine.MachineInput
import actron.statechart.machine.TransitionId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

class CitySearchRetryPathTest {
    @Test
    fun generatedWitnessShowsTheExactRetryEdgeAndItsSeparateTimer() {
        val witness = assertIs<RetrySearchResult.Witness>(findCitySearchRetry())
        val trace = witness.trace
        assertEquals(TransitionId(10), witness.edge)
        val retry = trace.steps.single { witness.edge in it.explained.decision.transitions }
        assertEquals(CitySearchAction.Retry, assertIs<MachineInput.Dispatch<CitySearchAction>>(retry.input).action)
        assertIs<CitySearchState.Error>(retry.before.context)
        assertEquals(CitySearchState.Debouncing("Paris", 2), retry.after.context)
        val timer = trace.steps.last()
        val fire = assertIs<MachineInput.TimerFired>(timer.input)
        assertEquals(350.milliseconds, fire.now - retry.input.now)
        assertEquals(
            retry.after.timers
                .getValue(fire.timer)
                .deadline,
            fire.now,
        )
        assertEquals(CitySearchState.Loading("Paris", 2), timer.after.context)
        val failure = trace.steps.single { it.after.context is CitySearchState.Error }
        val failedAction = assertIs<CitySearchAction.Failed>(assertIs<MachineInput.Dispatch<CitySearchAction>>(failure.input).action)
        assertEquals(failure.before.context.revision, failedAction.revision)
        assertTrue(
            failure.explained.explanation.guards
                .any { it.result == GuardCheck.Allowed },
        )

        val imported = WeatherRecording.import(WeatherRecording.codec.encode(searchRecording(trace)))
        val firstHit = imported.entries.indexOfFirst { witness.edge.index in it.snapshot.hits }
        assertEquals(trace.steps.indexOf(retry), firstHit)
        assertEquals(
            1L,
            imported.entries
                .last()
                .snapshot.hits
                .getValue(witness.edge.index),
        )
    }

    @Test
    fun sameEndpointsAndFinalStateDoNotCountAsRetry() {
        val witness = assertIs<RetrySearchResult.Witness>(findCitySearchRetry())
        val original = witness.trace
        val alternate =
            original.scenario.copy(
                inputs =
                    original.steps.map { step ->
                        if (witness.edge in step.explained.decision.transitions) {
                            MachineInput.Dispatch(CitySearchAction.ChangeQuery("Paris"), step.input.now)
                        } else {
                            step.input
                        }
                    },
            )
        val replay = citySearchRetryModel().record(alternate)
        replay.assertSuccess()
        assertEquals(
            original.steps
                .last()
                .after.context,
            replay.steps
                .last()
                .after.context,
        )
        assertTrue(TransitionId(9) in replay.coverage.transitions.covered)
        assertFalse(witness.edge in replay.coverage.transitions.covered)
    }

    @Test
    fun distinguishesAConfiguredPayloadGapFromDecisionAndDepthLimits() {
        assertIs<RetrySearchResult.MissingFailurePayload>(findCitySearchRetry(FailureDomain.Omitted))
        assertIs<RetrySearchResult.DecisionBudgetExhausted>(findCitySearchRetry(maxDecisions = 1))
        assertIs<RetrySearchResult.NotFoundWithinDepth>(findCitySearchRetry(maxDepth = 1))
    }
}
