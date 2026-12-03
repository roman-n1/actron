package actron.example.weather.app.assembly

import actron.decompose.MachineDiagnostics
import actron.decompose.MachineRecording
import actron.decompose.session.SessionMachine
import actron.decompose.session.restorable
import actron.decompose.session.sessionMachine
import actron.example.weather.core.component.BridgeEndpoint
import actron.example.weather.core.domain.City
import actron.example.weather.feature.cities.domain.CitySearchRepository
import actron.example.weather.feature.cities.presentation.CitySearchAction
import actron.example.weather.feature.cities.presentation.CitySearchComponent
import actron.example.weather.feature.cities.presentation.CitySearchEvent
import actron.example.weather.feature.cities.presentation.CitySearchMachine
import actron.example.weather.feature.cities.presentation.CitySearchState
import actron.example.weather.feature.weather.domain.HourlyForecastRepository
import actron.example.weather.feature.weather.domain.WeatherRepository
import actron.example.weather.feature.weather.presentation.CityWeatherComponent
import actron.example.weather.feature.weather.presentation.WeatherScreenEvent
import com.arkivanov.decompose.ComponentContext
import com.arkivanov.essenty.instancekeeper.getOrCreate
import kotlin.coroutines.CoroutineContext

/** Decompose retains each feature's machines; recording is optional. */
class DefaultCitySearchComponentFactory(
    repository: CitySearchRepository,
    private val uiContext: CoroutineContext,
    private val machineContext: CoroutineContext,
    private val settingsAction: @androidx.compose.runtime.Composable () -> Unit = {},
    private val recording: MachineRecording<CitySearchState, CitySearchAction, Unit, CitySearchEvent> = MachineRecording { _, _, handler -> MachineDiagnostics(handler) },
) {
    val definition = CitySearchMachine.create(repository).restorable()

    fun create(
        componentContext: ComponentContext,
        endpoint: BridgeEndpoint<CitySearchEvent.CitySelected>,
    ): CitySearchComponent {
        val store =
            componentContext.sessionMachine(
                key = "city-search",
                definition = definition,
                initial = CitySearchState.Idle(),
                recording = recording,
                coroutineContext = machineContext,
            )
        return CitySearchComponent(componentContext, endpoint, uiContext, store, settingsAction)
    }
}

class DefaultCityWeatherComponentFactory(
    repository: WeatherRepository,
    hourlyRepository: HourlyForecastRepository,
    private val uiContext: CoroutineContext,
    private val machineContext: CoroutineContext,
    private val recordings: (City) -> WeatherMachineRecordings = { WeatherMachineRecordings() },
) {
    private val definitions by lazy { WeatherMachineDefinitions(repository, hourlyRepository) }
    val sessionDefinitions: List<SessionMachine<*, *, *, *>> get() = definitions.all

    fun create(
        componentContext: ComponentContext,
        city: City,
        endpoint: BridgeEndpoint<WeatherScreenEvent.BackRequested>,
    ): CityWeatherComponent {
        val machines =
            componentContext.instanceKeeper.getOrCreate(key = "city-weather") {
                WeatherMachines(
                    componentContext = componentContext,
                    city = city,
                    definitions = definitions,
                    coroutineContext = machineContext,
                    recordings = recordings(city),
                ).also { it.start() }
            }
        return CityWeatherComponent(componentContext = componentContext, endpoint = endpoint, coroutineContext = uiContext, machines = machines)
    }
}
