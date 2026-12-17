package actron.example.weather.app.debug

import kotlin.test.Test
import kotlin.test.assertContains

class CitySearchSimulationCliTest {
    @Test
    fun consoleShowsDeclarationEligibilityAndDecisionSeparately() {
        val session = CitySearchSimulation()
        assertContains(session.execute("show"), "declared:")
        assertContains(session.execute("query London"), "Eligibility: Executable; decision: handled")
        assertContains(session.execute("tick 349"), "Debouncing")
        assertContains(session.execute("next"), "Loading")

        val stale = session.execute("result 0")
        assertContains(stale, "Eligibility: Blocked; decision: ignored")
        assertContains(stale, "Results belong to an older search")
        assertContains(session.execute("result 1"), "Success")
    }

    @Test
    fun consoleCanInspectAndRewindTheTimelineBeforeResettingIt() {
        val session = CitySearchSimulation()
        session.execute("query London")
        session.execute("tick 349")
        session.execute("next")
        assertContains(session.execute("history"), "+349ms [Debouncing]")
        assertContains(session.execute("back"), "Back: +349ms [Debouncing]")
        assertContains(session.execute("next"), "+350ms [Loading]")
        assertContains(session.execute("reset"), "Reset: +0s [Idle]")
        assertContains(session.execute("back"), "No earlier step")
    }
}
