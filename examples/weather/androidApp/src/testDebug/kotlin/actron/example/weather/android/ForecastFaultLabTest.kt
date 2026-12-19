package actron.example.weather.android

import actron.example.weather.core.domain.City
import actron.example.weather.core.mvi.RequestFailure
import actron.example.weather.feature.currentweather.presentation.CurrentWeatherAction
import actron.example.weather.feature.currentweather.presentation.CurrentWeatherState
import actron.example.weather.feature.weather.domain.WeatherReading
import actron.statechart.machine.MachineStore
import actron.statechart.test.VirtualMachineClock
import actron.test.startAndAwait
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class ForecastFaultLabTest {
    @Test
    fun retriesThroughTheWeatherRepositoryOnlyAfterReset() =
        runTest {
            val city = City("Paris", 48.8566, 2.3522)
            val actual = WeatherReading(city, 9.0, 7.0, 2.0, 0, "11:00")
            val prepared = actual.copy(temperature = 18.0)
            val calls = mutableListOf<City>()
            val lab =
                ForecastFaultLab { request ->
                    calls += request
                    actual
                }
            val store =
                MachineStore(
                    lab.machine,
                    CurrentWeatherState.Ready(city),
                    lab.handler,
                    backgroundScope,
                    VirtualMachineClock.startingNow(testScheduler),
                    StandardTestDispatcher(testScheduler),
                )
            try {
                store.startAndAwait()
                lab.select(ForecastFault.Delayed(3.seconds))
                store.dispatch(CurrentWeatherAction.Refresh)
                runCurrent()
                assertEquals(CurrentWeatherState.Loading(city), store.currentState.context)
                advanceTimeBy(2.seconds)
                runCurrent()
                assertEquals(
                    CurrentWeatherState.Error(city, RequestFailure.Unavailable("Forecast timed out")),
                    store.currentState.context,
                )
                advanceTimeBy(2.seconds)
                runCurrent()
                assertEquals(emptyList<City>(), calls)

                lab.select(ForecastFault.Offline)
                store.dispatch(CurrentWeatherAction.Refresh)
                runCurrent()
                assertEquals(
                    CurrentWeatherState.Error(city, RequestFailure.Unavailable("Simulated offline")),
                    store.currentState.context,
                )
                lab.select(ForecastFault.Prepared(prepared))
                store.dispatch(CurrentWeatherAction.Refresh)
                runCurrent()
                assertEquals(CurrentWeatherState.Success(city, prepared), store.currentState.context)
                assertEquals(emptyList<City>(), calls)

                lab.reset()
                store.dispatch(CurrentWeatherAction.Refresh)
                runCurrent()
                assertEquals(CurrentWeatherState.Success(city, actual), store.currentState.context)
                assertEquals(listOf(city), calls)
            } finally {
                store.closeAndJoin()
            }
        }

    @Test
    fun leavingTheLabCancelsAnInFlightDelayedRead() =
        runTest {
            val city = City("Paris", 48.8566, 2.3522)
            val actual = WeatherReading(city, 9.0, 7.0, 2.0, 0, "11:00")
            val calls = mutableListOf<City>()
            val lab =
                ForecastFaultLab { request ->
                    calls += request
                    actual
                }
            val store =
                MachineStore(
                    lab.machine,
                    CurrentWeatherState.Ready(city),
                    lab.handler,
                    backgroundScope,
                    VirtualMachineClock.startingNow(testScheduler),
                    StandardTestDispatcher(testScheduler),
                )
            try {
                store.startAndAwait()
                lab.select(ForecastFault.Delayed(1.seconds))
                store.dispatch(CurrentWeatherAction.Refresh)
                runCurrent()
                assertEquals(CurrentWeatherState.Loading(city), store.currentState.context)
                store.closeAndJoin()
                advanceTimeBy(3.seconds)
                runCurrent()
                assertEquals(emptyList<City>(), calls)
            } finally {
                store.closeAndJoin()
            }
        }
}
