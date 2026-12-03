package actron.example.weather.app.debug

import actron.decompose.session.RestorableComponent
import actron.example.weather.app.assembly.DefaultCitySearchComponentFactory
import actron.example.weather.app.assembly.DefaultCityWeatherComponentFactory
import actron.example.weather.app.root.WeatherRootComponent
import actron.example.weather.feature.cities.domain.CitySearchRepository
import actron.example.weather.feature.weather.domain.HourlyForecastRepository
import actron.example.weather.feature.weather.domain.WeatherRepository
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.arkivanov.decompose.ComponentContext
import kotlinx.coroutines.Dispatchers
import kotlin.coroutines.CoroutineContext

/** Debug assembly only: Actron owns checkpoint tracking, navigation restoration and replacement. */
fun restorableWeatherRoot(
    context: ComponentContext,
    weather: WeatherRepository,
    cities: CitySearchRepository,
    hourly: HourlyForecastRepository,
    history: WeatherHistory,
    settings: WeatherSettings,
    uiContext: CoroutineContext = Dispatchers.Main,
): RestorableComponent<WeatherRootComponent> {
    val searchFactory = DefaultCitySearchComponentFactory(cities, uiContext, uiContext, { WeatherSettingsButton(settings::open) }, history.recording())
    val weatherFactory = DefaultCityWeatherComponentFactory(weather, hourly, uiContext, uiContext, history::weatherRecordings)
    return RestorableComponent(context, "weather", "1", listOf(searchFactory.definition) + weatherFactory.sessionDefinitions, uiContext) { child ->
        WeatherRootComponent(child, uiContext, searchFactory, weatherFactory)
    }.also(history::connect)
}

@Composable
fun RestorableComponent<WeatherRootComponent>.Render() {
    val root by component.collectAsState()
    root.Render()
}
