package actron.example.weather.app.debug

import actron.example.weather.feature.cities.presentation.CitySearchAction
import actron.example.weather.feature.cities.presentation.CitySearchState
import actron.statechart.machine.ActionAvailability
import actron.statechart.machine.ActionExplanation
import actron.statechart.machine.DecisionOutcome
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

class CitySearchSimulationTest {
    @Test
    fun newInputRestartsTheVirtualTimerAndOldResultsCannotCommit() {
        val session = CitySearchSimulation()
        assertIs<CitySearchState.Idle>(session.snapshot.context)

        session.dispatch(CitySearchAction.ChangeQuery("London"))
        assertTrue(session.advance(349.milliseconds).isEmpty())
        assertIs<CitySearchState.Debouncing>(session.snapshot.context)

        session.dispatch(CitySearchAction.ChangeQuery("Paris"))
        assertTrue(session.advance(349.milliseconds).isEmpty())
        assertIs<CitySearchState.Debouncing>(session.snapshot.context)
        assertIs<DecisionOutcome.Handled>(session.nextTimer().single().outcome)
        assertEquals(699.milliseconds, session.now.sinceStart)
        assertEquals("Paris", assertIs<CitySearchState.Loading>(session.snapshot.context).query)

        val before = session.snapshot
        val old = CitySearchAction.Found(1, emptyList())
        val current = CitySearchAction.Found(2, emptyList())
        val availability = session.inspect(listOf(old, current))
        assertTrue(availability.declared.any { it.matcher.matches(old) })
        assertEquals(
            listOf(ActionAvailability.Blocked, ActionAvailability.Executable),
            availability.actions.map { it.availability },
        )
        val rejection = assertIs<ActionExplanation.Rejected>(availability.actions.first().explanation)
        assertEquals(
            "Results belong to an older search",
            rejection.rejection.guards
                .single()
                .reason,
        )
        assertIs<DecisionOutcome.Ignored>(session.dispatch(old).outcome)
        assertEquals(before, session.snapshot)
        assertIs<DecisionOutcome.Handled>(session.dispatch(current).outcome)
        assertEquals(CitySearchState.Success("Paris", 2, emptyList()), session.snapshot.context)
    }

    @Test
    fun rewindRestoresThePendingTimerAndClockBeforeTheLastStep() {
        val session = CitySearchSimulation()
        session.dispatch(CitySearchAction.ChangeQuery("London"))
        session.advance(349.milliseconds)
        val before = session.snapshot
        assertIs<DecisionOutcome.Handled>(session.nextTimer().single().outcome)
        val after = session.snapshot
        session.dispatch(CitySearchAction.Found(0, emptyList()))

        assertTrue(session.back())
        assertEquals(after, session.snapshot)
        assertTrue(session.back())
        assertEquals(349.milliseconds, session.now.sinceStart)
        assertEquals(before, session.snapshot)
        assertIs<DecisionOutcome.Handled>(session.nextTimer().single().outcome)
        assertEquals(350.milliseconds, session.now.sinceStart)
        assertEquals(after, session.snapshot)
    }

    @Test
    fun resetClearsTimelineAndDoesNotLeaveAFormerSearchTimer() {
        val session = CitySearchSimulation()
        val initial = session.snapshot
        assertEquals(false, session.back())
        session.dispatch(CitySearchAction.ChangeQuery("Tokyo"))
        session.advance(349.milliseconds)
        session.reset()

        assertEquals(initial, session.snapshot)
        assertEquals(0.milliseconds, session.now.sinceStart)
        assertTrue(session.nextTimer().isEmpty())
        assertEquals(false, session.back())
        session.dispatch(CitySearchAction.ChangeQuery("Oslo"))
        assertIs<DecisionOutcome.Handled>(session.nextTimer().single().outcome)
        assertEquals("Oslo", assertIs<CitySearchState.Loading>(session.snapshot.context).query)
    }

    @Test
    fun onlyTheLatestRewindPointsAreKept() {
        val session = CitySearchSimulation()
        repeat(130) { session.advance(1.milliseconds) }
        assertEquals(128, session.history.size)
        repeat(128) { assertTrue(session.back()) }
        assertEquals(2.milliseconds, session.now.sinceStart)
        assertEquals(false, session.back())
    }

    @Test
    fun sameInputHasTheSameOutcomeInIndependentSessions() {
        val first = CitySearchSimulation()
        val second = CitySearchSimulation()

        first.dispatch(CitySearchAction.ChangeQuery("Tokyo"))
        assertIs<CitySearchState.Idle>(second.snapshot.context)
        assertTrue(second.nextTimer().isEmpty())
        second.dispatch(CitySearchAction.ChangeQuery("Tokyo"))
        val before = first.snapshot
        assertTrue(first.advance(349.milliseconds).isEmpty())
        assertEquals(before, first.snapshot)
        assertIs<DecisionOutcome.Handled>(first.advance(1.milliseconds).single().outcome)
        assertIs<DecisionOutcome.Handled>(second.advance(350.milliseconds).single().outcome)
        assertEquals(first.now, second.now)
        assertEquals(first.snapshot, second.snapshot)
    }
}
