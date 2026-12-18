package actron.example.weather

import actron.example.weather.feature.cities.presentation.CitySearchAction
import actron.example.weather.feature.cities.presentation.CitySearchState
import actron.statechart.machine.MachineInput
import actron.statechart.machine.TransitionId
import actron.statechart.test.MachineScenario
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

class GeneratedCitySearchRetryTest {
    @Test
    fun compiledFixtureRunsWithoutSearchingForThePathAgain() {
        val inputs = generatedCitySearchRetry()
        checkRetryAndTimer(inputs)
    }

    @Test
    fun changingQueryCannotReplaceRetryEvenWithTheSameFinalState() {
        val alternate =
            generatedCitySearchRetry().map { input ->
                if (input is MachineInput.Dispatch && input.action == CitySearchAction.Retry) {
                    MachineInput.Dispatch(CitySearchAction.ChangeQuery("Paris"), input.now)
                } else {
                    input
                }
            }
        val replay = citySearchRetryModel().record(MachineScenario("same destination", alternate))
        replay.assertSuccess()
        assertEquals(
            CitySearchState.Loading("Paris", 2),
            replay.steps
                .last()
                .after.context,
        )
        val failure = assertFailsWith<AssertionError> { checkRetryAndTimer(alternate) }
        assertTrue(failure.message.orEmpty().contains("exact version-19 Retry edge"))
    }

    private fun checkRetryAndTimer(inputs: List<MachineInput<CitySearchAction>>) {
        val replay = citySearchRetryModel().record(MachineScenario("generated Retry", inputs))
        replay.assertSuccess()
        val retrySteps = replay.steps.filter { TransitionId(10) in it.explained.decision.transitions }
        assertEquals(1, retrySteps.size, "Expected exactly one hit on the exact version-19 Retry edge")
        val retry = retrySteps.single()
        assertIs<CitySearchState.Error>(retry.before.context)
        assertEquals(CitySearchState.Debouncing("Paris", 2), retry.after.context)
        val next = replay.steps.drop(replay.steps.indexOf(retry) + 1).single()
        val timer = assertIs<MachineInput.TimerFired>(next.input)
        assertEquals(350.milliseconds, timer.now - retry.input.now)
        assertEquals(
            timer.now,
            retry.after.timers
                .getValue(timer.timer)
                .deadline,
        )
        assertEquals(CitySearchState.Loading("Paris", 2), next.after.context)
    }
}
