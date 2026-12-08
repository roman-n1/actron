@file:OptIn(androidx.compose.ui.test.ExperimentalTestApi::class, kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package actron.example.weather

import actron.decompose.session.SessionContinuation
import actron.example.weather.app.debug.Render
import actron.example.weather.app.debug.WeatherDebugLayout
import actron.example.weather.app.debug.WeatherHistory
import actron.example.weather.app.debug.WeatherSettings
import actron.example.weather.app.debug.restorableWeatherRoot
import actron.example.weather.app.theme.WeatherTheme
import actron.example.weather.core.domain.City
import actron.example.weather.feature.cities.domain.CityOption
import actron.example.weather.feature.cities.presentation.CitySearchComponent
import actron.example.weather.feature.weather.presentation.CityWeatherComponent
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runComposeUiTest
import com.arkivanov.decompose.DefaultComponentContext
import com.arkivanov.essenty.lifecycle.LifecycleRegistry
import com.arkivanov.essenty.lifecycle.destroy
import com.arkivanov.essenty.lifecycle.resume
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class WeatherHistoryNavigationUiTest {
    @Test
    fun arrowsSwitchScreensAtCitySelectionWithoutReplayingLiveNavigation() =
        runComposeUiTest {
            val city = City("Lisbon", 38.72, -9.14)
            val scheduler = TestCoroutineScheduler()
            val lifecycle = LifecycleRegistry()
            val history = WeatherHistory()
            val settings = WeatherSettings()
            val root =
                runOnIdle {
                    restorableWeatherRoot(
                        DefaultComponentContext(lifecycle),
                        weather = { awaitCancellation() },
                        cities = { listOf(CityOption(city = city)) },
                        hourly = { awaitCancellation() },
                        history = history,
                        settings = settings,
                        uiContext = StandardTestDispatcher(scheduler),
                    ).also {
                        lifecycle.resume()
                        scheduler.runCurrent()
                    }
                }
            try {
                setContent {
                    WeatherTheme { WeatherDebugLayout(history, settings = settings) { root.Render() } }
                }
                onNodeWithTag("city-search").performTextInput("Lis")
                runOnIdle {
                    scheduler.runCurrent()
                    scheduler.advanceTimeBy(350)
                    scheduler.runCurrent()
                }
                onNodeWithTag("city-Lisbon").performClick()
                runOnIdle { scheduler.runCurrent() }
                onNodeWithTag("weather-city").assertTextContains("Lisbon", substring = true)

                val entries = runOnIdle { history.timeline.entries.value }
                val selected = entries.indexOfFirst { it.details.input.startsWith("SelectCity(") }
                val beforeSelection = entries[selected - 1].id
                runOnIdle { history.panelVisible.value = true }
                onNodeWithTag("history-mode-history").performClick()
                onNodeWithTag("history-events").performScrollToNode(hasTestTag("history-entry-$beforeSelection"))
                onNodeWithTag("history-entry-$beforeSelection").performClick()
                onNodeWithTag("cities-screen").assertExists()
                onNodeWithTag("weather-screen").assertDoesNotExist()

                onNodeWithTag("history-next").performClick()
                assertEquals(
                    entries[selected].id,
                    runOnIdle {
                        history.panel.preview
                            .single()
                            .id
                    },
                )
                assertIs<SessionContinuation.Unavailable>(
                    runOnIdle {
                        history.panel.preview
                            .single()
                            .snapshot.continuation
                    },
                )
                onNodeWithTag("weather-city").assertTextContains("Lisbon", substring = true)
                onNodeWithTag("cities-screen").assertDoesNotExist()

                onNodeWithTag("history-previous").performClick()
                onNodeWithTag("cities-screen").assertExists()
                onNodeWithTag("weather-screen").assertDoesNotExist()
                runOnIdle {
                    assertEquals(entries, history.timeline.entries.value)
                    assertIs<CityWeatherComponent>(root.component.value.stack.value.active.instance)
                }
                onNodeWithTag("history-live").performClick()
                onNodeWithTag("weather-city").assertTextContains("Lisbon", substring = true)
                onNodeWithTag("weather-back").performClick()
                runOnIdle { scheduler.runCurrent() }
                onNodeWithTag("cities-screen").assertExists()

                val afterBack = runOnIdle { history.timeline.entries.value }
                val back = afterBack.indexOfFirst { it.machine.stableId == "city-weather" && it.details.input == "Back" }
                val beforeBack = afterBack[back - 1].id
                onNodeWithTag("history-mode-history").performClick()
                onNodeWithTag("history-events").performScrollToNode(hasTestTag("history-entry-$beforeBack"))
                onNodeWithTag("history-entry-$beforeBack").performClick()
                onNodeWithTag("weather-city").assertTextContains("Lisbon", substring = true)
                onNodeWithTag("history-next").performClick()
                assertEquals(
                    afterBack[back].id,
                    runOnIdle {
                        history.panel.preview
                            .single()
                            .id
                    },
                )
                onNodeWithTag("cities-screen").assertExists()
                onNodeWithTag("city-search").assertTextContains("Lis")
                onNodeWithTag("weather-screen").assertDoesNotExist()
                onNodeWithTag("history-previous").performClick()
                onNodeWithTag("weather-city").assertTextContains("Lisbon", substring = true)
                runOnIdle {
                    assertEquals(afterBack, history.timeline.entries.value)
                    assertIs<CitySearchComponent>(root.component.value.stack.value.active.instance)
                }
            } finally {
                runOnIdle {
                    root.close()
                    lifecycle.destroy()
                }
            }
        }
}
