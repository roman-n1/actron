@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package actron.example.weather

import actron.core.Action
import actron.core.Event
import actron.decompose.MachineDiagnostics
import actron.decompose.MachineRecording
import actron.diagnostics.CausalTraceHub
import actron.example.weather.app.assembly.WeatherMachineDefinitions
import actron.example.weather.app.assembly.WeatherMachineRecordings
import actron.example.weather.app.assembly.WeatherMachines
import actron.example.weather.core.component.ParentBridge
import actron.example.weather.core.domain.City
import actron.example.weather.feature.currentweather.presentation.CurrentWeatherAction
import actron.example.weather.feature.weather.presentation.CityWeatherComponent
import actron.example.weather.feature.weather.presentation.CityWeatherIntent
import actron.example.weather.feature.weather.presentation.WeatherScreenEvent
import actron.observability.StoreInstanceId
import actron.statechart.machine.MachineClock
import com.arkivanov.decompose.DefaultComponentContext
import com.arkivanov.essenty.lifecycle.LifecycleRegistry
import com.arkivanov.essenty.lifecycle.destroy
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.time.TestTimeSource

class WeatherRefreshTraceTest {
    @Test
    fun refreshShowsOnlyObservedRecipientsEvenWithAnotherInputAtTheSameTime() =
        runTest {
            val hub = CausalTraceHub()
            val lifecycle = LifecycleRegistry()
            val context = DefaultComponentContext(lifecycle)
            val machines =
                WeatherMachines(
                    componentContext = context,
                    city = City("Paris", 48.86, 2.35),
                    definitions = WeatherMachineDefinitions({ awaitCancellation() }, { awaitCancellation() }),
                    coroutineContext = coroutineContext,
                    recordings =
                        WeatherMachineRecordings(
                            screen = hub.recording("weather-screen"),
                            current = hub.recording("weather-current"),
                            hourly = hub.recording("weather-hourly"),
                            advice = hub.recording("weather-advice"),
                        ),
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
                component.onUiEvent(CityWeatherIntent.Refresh)
                runCurrent()
                val observed = hub.snapshot()
                val selected = observed.single { it.origin.store.value == "weather-screen" && it.inputKind == "dispatch" }
                val sequence = traceSequence(observed, selected.origin)
                val deliveries = sequence.filter { " bridge " in it }
                assertEquals(3, deliveries.size)
                assertEquals(
                    setOf("weather-current", "weather-hourly", "weather-advice"),
                    deliveries.map { it.substringAfter(" -> ").substringBefore(" #") }.toSet(),
                )
                val emitter = observed.single { it.parent == selected.origin && it.inputKind == "entry-result" && it.effects.isNotEmpty() }
                assertEquals(setOf("weather-screen #${emitter.origin.sequence}"), deliveries.map { it.substringBefore(" -> ") }.toSet())
                assertEquals(sequence, traceSequence(observed.reversed(), selected.origin))

                machines.current.dispatch(CurrentWeatherAction.Refresh)
                runCurrent()
                val later = hub.snapshot()
                val independent = later.single { it.origin.store.value == "weather-current" && it.inputKind == "dispatch" }
                assertEquals(selected.now, independent.now)
                assertEquals(sequence, traceSequence(later, selected.origin))
                assertFalse(sequence.any { "#${independent.origin.sequence} " in it })
                println(sequence.joinToString("\n"))

                val child = observed.first { it.parent == emitter.origin }
                val copyOrigin =
                    child.origin.copy(
                        store = StoreInstanceId("second-instance"),
                        sequence = later.last().origin.sequence + 1,
                    )
                val sameDefinition = child.copy(origin = copyOrigin)
                val withSecondInstance = traceSequence(observed + sameDefinition, selected.origin)
                val secondDelivery =
                    "${emitter.origin.store.value} #${emitter.origin.sequence} -> " +
                        "second-instance #${copyOrigin.sequence} bridge ${child.outcome}"
                assertEquals(sequence + secondDelivery, withSecondInstance)
                assertEquals(
                    listOf("gap: missing parent -> ${child.origin.store.value} #${child.origin.sequence} bridge ${child.outcome}"),
                    traceSequence(listOf(child), child.origin),
                )
            } finally {
                lifecycle.destroy()
                machines.onDestroy()
                runCurrent()
            }
        }
}

private fun <C : Any, A : Action, E : Event> CausalTraceHub.recording(store: String): MachineRecording<C, A, Unit, E> =
    MachineRecording { machine, _, handler ->
        MachineDiagnostics(handler, observers = listOf(observer(machine, StoreInstanceId(store))))
    }
