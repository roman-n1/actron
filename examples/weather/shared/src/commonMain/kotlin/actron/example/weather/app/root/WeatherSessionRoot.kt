package actron.example.weather.app.root

import actron.decompose.session.RestorableComponent
import actron.example.weather.app.assembly.DefaultCitySearchComponentFactory
import actron.example.weather.app.assembly.DefaultCityWeatherComponentFactory
import com.arkivanov.decompose.ComponentContext
import kotlin.coroutines.CoroutineContext

/** Both Android variants use the Activity's Decompose StateKeeper, without coupling to recording. */
fun weatherSessionRoot(
    context: ComponentContext,
    searchFactory: DefaultCitySearchComponentFactory,
    weatherFactory: DefaultCityWeatherComponentFactory,
    uiContext: CoroutineContext,
): RestorableComponent<WeatherRootComponent> =
    RestorableComponent(
        parent = context,
        identity = "weather",
        version = "1",
        machines = listOf(searchFactory.definition) + weatherFactory.sessionDefinitions,
        savedStateKey = "weather-session",
        coroutineContext = uiContext,
    ) { child ->
        WeatherRootComponent(child, uiContext, searchFactory, weatherFactory)
    }
