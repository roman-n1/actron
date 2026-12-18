package actron.example.weather.android

import actron.example.weather.core.domain.City
import actron.example.weather.core.mvi.NoEvent
import actron.example.weather.core.mvi.RequestFailure
import actron.example.weather.feature.currentweather.presentation.CurrentWeatherAction
import actron.example.weather.feature.currentweather.presentation.CurrentWeatherState
import actron.example.weather.feature.weather.domain.WeatherReading
import actron.example.weather.feature.weather.domain.WeatherRepository
import actron.statechart.ActionMatcher
import actron.statechart.AtomicState
import actron.statechart.CompoundState
import actron.statechart.EffectKey
import actron.statechart.GuardKey
import actron.statechart.StateChartDefinition
import actron.statechart.StateId
import actron.statechart.Transition
import actron.statechart.Trigger
import actron.statechart.machine.CommandHandler
import actron.statechart.machine.DefinitionId
import actron.statechart.machine.DefinitionVersion
import actron.statechart.machine.Machine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Separate Android debug experiment. The saved version-5 forecast screen still owns its
 * production entry work; neither its definition nor its archives are migrated by this lab.
 */
internal class ForecastFaultLab(
    private val repository: WeatherRepository,
) {
    private val selected = MutableStateFlow<ForecastFault>(ForecastFault.PassThrough)
    val rule = selected.asStateFlow()
    val machine = forecastLabMachine()
    val handler =
        CommandHandler<ReadForecast, CurrentWeatherAction> { envelope, results ->
            val city = envelope.command.city
            val response =
                when (val fault = selected.value) {
                    ForecastFault.PassThrough -> {
                        read(city)
                    }

                    ForecastFault.Offline -> {
                        CurrentWeatherAction.Failed("Simulated offline")
                    }

                    is ForecastFault.Prepared -> {
                        CurrentWeatherAction.Loaded(fault.reading.copy(city = city))
                    }

                    is ForecastFault.Delayed -> {
                        delay(fault.duration)
                        currentCoroutineContext().ensureActive()
                        read(city)
                    }
                }
            results.result(response)
        }

    fun select(fault: ForecastFault) {
        selected.value = fault
    }

    /** Reset applies to the next command; an in-flight command owns its sampled rule. */
    fun reset() = select(ForecastFault.PassThrough)

    private suspend fun read(city: City): CurrentWeatherAction =
        try {
            CurrentWeatherAction.Loaded(repository.load(city))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            CurrentWeatherAction.Failed("Forecast unavailable")
        }
}

internal sealed interface ForecastFault {
    data object PassThrough : ForecastFault

    data object Offline : ForecastFault

    data class Prepared(
        val reading: WeatherReading,
    ) : ForecastFault

    data class Delayed(
        val duration: Duration,
    ) : ForecastFault {
        init {
            require(duration.isFinite() && duration > Duration.ZERO) { "Delay must be finite and positive" }
        }
    }
}

internal data class ReadForecast(
    val city: City,
)

private fun forecastLabMachine(): Machine<CurrentWeatherState, CurrentWeatherAction, ReadForecast, NoEvent> {
    val root = StateId("Root")
    val ready = StateId("Ready")
    val loading = StateId("Loading")
    val success = StateId("Success")
    val error = StateId("Error")
    val refresh = ActionMatcher.of<CurrentWeatherAction.Refresh>("Refresh")
    val chart =
        StateChartDefinition(
            root,
            listOf(
                CompoundState(root, initial = ready),
                AtomicState(ready, parent = root),
                AtomicState(loading, parent = root),
                AtomicState(success, parent = root),
                AtomicState(error, parent = root),
            ),
            listOf(
                Transition(ready, loading, refresh, effect = EffectKey("loading")),
                Transition(success, loading, refresh, effect = EffectKey("loading")),
                Transition(error, loading, refresh, effect = EffectKey("loading")),
                Transition(loading, success, ActionMatcher.of<CurrentWeatherAction.Loaded>("Loaded"), guard = GuardKey("same-city"), effect = EffectKey("loaded")),
                Transition(loading, error, ActionMatcher.of<CurrentWeatherAction.Failed>("Failed"), effect = EffectKey("offline")),
                Transition(loading, error, Trigger.After(2.seconds), effect = EffectKey("timed-out")),
            ),
        )
    return Machine(DefinitionId("android-forecast-fault-lab"), DefinitionVersion("1"), chart) {
        guard("same-city") { state, action -> (action as CurrentWeatherAction.Loaded).reading.city == state.context.city }
        effect("loading") { state, _ -> CurrentWeatherState.Loading(state.city) }
        effect("loaded") { state, action -> CurrentWeatherState.Success(state.city, (action as CurrentWeatherAction.Loaded).reading) }
        effect("offline") { state, action ->
            CurrentWeatherState.Error(state.city, RequestFailure.Unavailable((action as CurrentWeatherAction.Failed).message))
        }
        effect("timed-out") { state, _ -> CurrentWeatherState.Error(state.city, RequestFailure.Unavailable("Forecast timed out")) }
        onEnter(loading) { command(ReadForecast(state.city)) }
    }
}
