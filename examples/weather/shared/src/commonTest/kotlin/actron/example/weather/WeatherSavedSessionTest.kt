@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package actron.example.weather

import actron.example.weather.app.assembly.DefaultCitySearchComponentFactory
import actron.example.weather.app.assembly.DefaultCityWeatherComponentFactory
import actron.example.weather.app.root.weatherSessionRoot
import actron.example.weather.core.fixtures.demoCities
import actron.example.weather.feature.cities.domain.CityOption
import actron.example.weather.feature.cities.presentation.CitySearchComponent
import actron.example.weather.feature.cities.presentation.CitySearchIntent
import actron.example.weather.feature.cities.presentation.toSearchSelection
import actron.example.weather.feature.weather.domain.ForecastHour
import actron.example.weather.feature.weather.domain.HourlyForecast
import actron.example.weather.feature.weather.domain.WeatherReading
import actron.example.weather.feature.weather.presentation.CityWeatherComponent
import actron.example.weather.feature.weather.presentation.CityWeatherIntent
import com.arkivanov.decompose.DefaultComponentContext
import com.arkivanov.essenty.lifecycle.LifecycleRegistry
import com.arkivanov.essenty.lifecycle.destroy
import com.arkivanov.essenty.lifecycle.resume
import com.arkivanov.essenty.statekeeper.SerializableContainer
import com.arkivanov.essenty.statekeeper.StateKeeperDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class WeatherSavedSessionTest {
    @Test
    fun androidHostRestoresSearchAndWeatherWithoutRepeatingCompletedRequests() =
        runTest {
            val city = demoCities.first()
            var searches = 0
            var currentRequests = 0
            var hourlyRequests = 0
            val search =
                DefaultCitySearchComponentFactory(
                    repository = {
                        searches++
                        listOf(CityOption(city))
                    },
                    uiContext = coroutineContext,
                    machineContext = coroutineContext,
                )
            val weather =
                DefaultCityWeatherComponentFactory(
                    repository = { selected ->
                        currentRequests++
                        WeatherReading(selected, 10.0, 9.0, 1.0, 61, "2026-12-03T10:00")
                    },
                    hourlyRepository = { selected ->
                        hourlyRequests++
                        HourlyForecast(selected, listOf(ForecastHour("12:00", 10.0, 1.0, 0)))
                    },
                    uiContext = coroutineContext,
                    machineContext = coroutineContext,
                )
            val lifecycle = LifecycleRegistry().apply { resume() }
            val stateKeeper = StateKeeperDispatcher()
            val original = weatherSessionRoot(DefaultComponentContext(lifecycle, stateKeeper = stateKeeper), search, weather, coroutineContext)
            val (expected, saved) =
                try {
                    runCurrent()
                    val cities = assertIs<CitySearchComponent>(original.component.value.stack.value.active.instance)
                    cities.onUiEvent(CitySearchIntent.QueryChanged(city.name))
                    advanceTimeBy(350)
                    runCurrent()
                    cities.onUiEvent(city.toSearchSelection())
                    runCurrent()
                    val details = assertIs<CityWeatherComponent>(original.component.value.stack.value.active.instance)
                    assertTrue(
                        details.state.value.advice
                            .isNotEmpty(),
                    )
                    details.onUiEvent(CityWeatherIntent.DismissAdvice)
                    runCurrent()
                    assertTrue(
                        details.state.value.advice
                            .isEmpty(),
                    )
                    details.state.value to Json.encodeToString(SerializableContainer.serializer(), stateKeeper.save())
                } finally {
                    lifecycle.destroy()
                }
            runCurrent()

            val newLifecycle = LifecycleRegistry().apply { resume() }
            val newState = StateKeeperDispatcher(Json.decodeFromString(SerializableContainer.serializer(), saved))
            val recreated = weatherSessionRoot(DefaultComponentContext(newLifecycle, stateKeeper = newState), search, weather, coroutineContext)
            val savedAfterBack =
                try {
                    runCurrent()
                    val stack = recreated.component.value.stack.value
                    val details = assertIs<CityWeatherComponent>(stack.active.instance)
                    assertEquals(expected, details.state.value)
                    val cities = assertIs<CitySearchComponent>(stack.backStack.single().instance)
                    assertEquals(city.name, cities.state.value.query)
                    assertEquals(1, cities.state.value.results.size)
                    assertEquals(1, searches)
                    assertEquals(2, currentRequests) // Current weather and advice are independent requests.
                    assertEquals(1, hourlyRequests)
                    details.onUiEvent(CityWeatherIntent.Back)
                    runCurrent()
                    Json.encodeToString(SerializableContainer.serializer(), newState.save())
                } finally {
                    newLifecycle.destroy()
                }

            val afterBackLifecycle = LifecycleRegistry().apply { resume() }
            val afterBackState = StateKeeperDispatcher(Json.decodeFromString(SerializableContainer.serializer(), savedAfterBack))
            val afterBack = weatherSessionRoot(DefaultComponentContext(afterBackLifecycle, stateKeeper = afterBackState), search, weather, coroutineContext)
            try {
                runCurrent()
                val cities = assertIs<CitySearchComponent>(afterBack.component.value.stack.value.active.instance)
                assertEquals(city.name, cities.state.value.query)
                assertEquals(1, cities.state.value.results.size)
                assertEquals(1, searches)
            } finally {
                afterBackLifecycle.destroy()
            }
        }
}
