@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package actron.example.weather

import actron.example.weather.app.debug.WeatherDisplay
import actron.example.weather.app.debug.WeatherHistory
import actron.example.weather.app.debug.WeatherHistoryFrame
import actron.example.weather.feature.cities.domain.CitySearchRepository
import actron.example.weather.feature.cities.presentation.CitySearchComponent
import actron.example.weather.feature.cities.presentation.CitySearchIntent
import actron.example.weather.feature.cities.presentation.CitySearchState
import actron.example.weather.feature.weather.domain.HourlyForecastRepository
import actron.example.weather.feature.weather.domain.WeatherRepository
import actron.timetravel.HistoryEntry
import com.arkivanov.decompose.DefaultComponentContext
import com.arkivanov.essenty.lifecycle.LifecycleRegistry
import com.arkivanov.essenty.lifecycle.destroy
import com.arkivanov.essenty.lifecycle.resume
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class WeatherMicrostepsTest {
    @Test
    fun realSearchInputRecordsTwoStepsButOnlyOneHistoryEvent() =
        runTest {
            withWeatherSearchMicrosteps { _, nonempty, cleared ->
                val entered = assertIs<WeatherDisplay.Search>(nonempty.snapshot.screen).state
                assertIs<CitySearchState.Debouncing>(entered)
                val reset = assertIs<WeatherDisplay.Search>(cleared.snapshot.screen).state
                assertIs<CitySearchState.Idle>(reset)
                val nonemptySteps =
                    nonempty.details.explanation
                        .lines()
                        .filter { it.startsWith("1. ") || it.startsWith("2. ") }
                assertEquals(2, nonemptySteps.size)
                assertTrue(nonemptySteps[0].contains("Idle → QueryChanged"))
                assertTrue(nonemptySteps[1].contains("QueryChanged → Debouncing"))
                assertTrue(cleared.details.explanation.contains("QueryChanged → Idle"))
            }
        }
}

internal suspend fun TestScope.withWeatherSearchMicrosteps(
    check: suspend (WeatherHistory, HistoryEntry<WeatherHistoryFrame>, HistoryEntry<WeatherHistoryFrame>) -> Unit,
) {
    val lifecycle = LifecycleRegistry()
    val history = WeatherHistory()
    val root =
        weatherRootFixture(
            DefaultComponentContext(lifecycle),
            WeatherRepository { error("The forecast must not be fetched") },
            CitySearchRepository { error("Virtual time has not reached the debounce") },
            HourlyForecastRepository { error("The forecast must not be fetched") },
            uiContext = coroutineContext,
            machineContext = coroutineContext,
            history = history,
        )
    lifecycle.resume()
    try {
        testScheduler.runCurrent()
        val component = root.stack.value.active.instance as CitySearchComponent
        val before = history.timeline.entries.value.size
        component.onUiEvent(CitySearchIntent.QueryChanged("London"))
        testScheduler.runCurrent()
        val nonempty =
            history.timeline.entries.value
                .drop(before)
                .single()
        component.onUiEvent(CitySearchIntent.QueryChanged(""))
        testScheduler.runCurrent()
        val cleared =
            history.timeline.entries.value
                .drop(before + 1)
                .single()
        check(history, nonempty, cleared)
    } finally {
        lifecycle.destroy()
        testScheduler.runCurrent()
    }
}
