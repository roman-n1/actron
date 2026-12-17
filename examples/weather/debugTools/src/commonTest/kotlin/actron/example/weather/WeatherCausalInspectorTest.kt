@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package actron.example.weather

import actron.example.weather.app.assembly.WeatherMachineDefinitions
import actron.example.weather.app.assembly.WeatherMachines
import actron.example.weather.app.debug.WeatherCausalRoute
import actron.example.weather.app.debug.WeatherCausalSequence
import actron.example.weather.app.debug.WeatherHistory
import actron.example.weather.app.debug.weatherRecordings
import actron.example.weather.core.component.ParentBridge
import actron.example.weather.core.domain.City
import actron.example.weather.feature.currentweather.presentation.CurrentWeatherAction
import actron.example.weather.feature.weather.presentation.CityWeatherComponent
import actron.example.weather.feature.weather.presentation.CityWeatherIntent
import actron.example.weather.feature.weather.presentation.WeatherScreenEvent
import actron.statechart.machine.MachineClock
import com.arkivanov.decompose.DefaultComponentContext
import com.arkivanov.essenty.lifecycle.LifecycleRegistry
import com.arkivanov.essenty.lifecycle.destroy
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.TestTimeSource

class WeatherCausalInspectorTest {
    @Test
    fun realRefreshKeepsThreeLinkedRecipientsWhenAnIndependentRefreshArrives() =
        runTest {
            withWeatherRefresh { history, root, machines ->
                val before = assertIs<WeatherCausalSequence.Available>(history.causalSequence(root))
                val linked = before.rows.map { it.route }.filterIsInstance<WeatherCausalRoute.Linked>()
                assertTrue(linked.any { it.from == it.to })
                assertEquals(
                    setOf("weather-current", "weather-hourly", "weather-advice"),
                    linked.filter { it.from != it.to }.map { before.participants[it.to].substringBefore('#') }.toSet(),
                )
                val shown = before.rows.map { it.entryId }.toSet()
                val cancelled =
                    history.timeline.entries.value
                        .filter { it.id in shown }
                        .flatMap { it.details.operations }
                assertTrue(cancelled.any { it.startsWith("Cancel scope ") })
                machines.current.dispatch(CurrentWeatherAction.Refresh)
                runCurrent()
                assertEquals(before, history.causalSequence(root))
            }
        }

    @Test
    fun aSecondWeatherInstanceDoesNotRewriteTheFirstChain() =
        runTest {
            withWeatherRefresh { history, root, _ ->
                val first = assertIs<WeatherCausalSequence.Available>(history.causalSequence(root))
                withWeatherRefresh(history) { _, otherRoot, _ ->
                    val second = assertIs<WeatherCausalSequence.Available>(history.causalSequence(otherRoot))
                    assertTrue(first.participants.none { it in second.participants })
                    assertEquals(first, history.causalSequence(root))
                }
            }
        }

    @Test
    fun aRetainedRecipientShowsAGapWhenThePredecessorLeavesTheHistory() =
        runTest {
            withWeatherRefresh { history, root, _ ->
                val entries = history.timeline.entries.value
                val recipient = entries.first { it.id > root && it.details.source == "Bridge" }
                val older = entries.indexOf(recipient)
                repeat(history.capacity - entries.size + older) {
                    history.timeline.append(recipient.machine, recipient.branch, recipient.details, recipient.snapshot)
                }
                val sequence = assertIs<WeatherCausalSequence.Available>(history.causalSequence(recipient.id))
                assertIs<WeatherCausalRoute.Gap>(sequence.rows.single { it.entryId == recipient.id }.route)
            }
        }
}

internal suspend fun TestScope.withWeatherRefresh(
    history: WeatherHistory = WeatherHistory(),
    check: suspend (WeatherHistory, Long, WeatherMachines) -> Unit,
) {
    val lifecycle = LifecycleRegistry()
    val context = DefaultComponentContext(lifecycle)
    val city = City("Paris", 48.86, 2.35)
    val machines =
        WeatherMachines(
            componentContext = context,
            city = city,
            definitions = WeatherMachineDefinitions({ awaitCancellation() }, { awaitCancellation() }),
            coroutineContext = coroutineContext,
            recordings = history.weatherRecordings(city),
            clock = MachineClock.monotonic(TestTimeSource()),
        )
    val component =
        CityWeatherComponent(
            componentContext = context,
            endpoint = ParentBridge<WeatherScreenEvent.BackRequested>().endpoint,
            coroutineContext = coroutineContext,
            machines = machines,
        )
    try {
        machines.start()
        runCurrent()
        val before =
            history.timeline.entries.value
                .last()
                .id
        component.onUiEvent(CityWeatherIntent.Refresh)
        runCurrent()
        val root =
            history.timeline.entries.value
                .single { it.id > before && it.machine.stableId == "city-weather" && it.details.input == "Refresh" }
        check(history, root.id, machines)
    } finally {
        lifecycle.destroy()
        machines.onDestroy()
        runCurrent()
    }
}
