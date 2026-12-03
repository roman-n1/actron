@file:OptIn(com.arkivanov.decompose.DelicateDecomposeApi::class)

package actron.example.weather.app.root

import actron.example.weather.app.assembly.DefaultCitySearchComponentFactory
import actron.example.weather.app.assembly.DefaultCityWeatherComponentFactory
import actron.example.weather.core.component.BaseComponent
import actron.example.weather.core.component.ParentBridge
import actron.example.weather.core.domain.City
import actron.example.weather.feature.cities.presentation.CitySearchEvent
import actron.example.weather.feature.weather.presentation.WeatherScreenEvent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import com.arkivanov.decompose.ComponentContext
import com.arkivanov.decompose.extensions.compose.stack.Children
import com.arkivanov.decompose.extensions.compose.stack.animation.slide
import com.arkivanov.decompose.extensions.compose.stack.animation.stackAnimation
import com.arkivanov.decompose.extensions.compose.subscribeAsState
import com.arkivanov.decompose.router.stack.ChildStack
import com.arkivanov.decompose.router.stack.StackNavigation
import com.arkivanov.decompose.router.stack.childStack
import com.arkivanov.decompose.router.stack.pop
import com.arkivanov.decompose.router.stack.push
import com.arkivanov.decompose.value.Value
import com.arkivanov.essenty.lifecycle.doOnDestroy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.coroutines.CoroutineContext

class WeatherRootComponent(
    componentContext: ComponentContext,
    uiContext: CoroutineContext,
    private val searchFactory: DefaultCitySearchComponentFactory,
    private val weatherFactory: DefaultCityWeatherComponentFactory,
) {
    private val searchNews = ParentBridge<CitySearchEvent.CitySelected>()
    private val weatherNews = ParentBridge<WeatherScreenEvent.BackRequested>()

    // Navigation is a host concern, independent of the feature machines.
    private val navigation = StackNavigation<ChildConfiguration>()
    val stack: Value<ChildStack<*, BaseComponent>> =
        componentContext.childStack(
            source = navigation,
            serializer = ChildConfiguration.serializer(),
            initialConfiguration = ChildConfiguration.Search(),
            handleBackButton = true,
            childFactory = ::createChild,
        )

    init {
        val scope = CoroutineScope(uiContext + SupervisorJob())
        componentContext.lifecycle.doOnDestroy { scope.cancel() }
        scope.launch(start = CoroutineStart.UNDISPATCHED) { searchNews.news.collect { openWeather(it.city) } }
        scope.launch(start = CoroutineStart.UNDISPATCHED) { weatherNews.news.collect { closeWeather() } }
    }

    private fun createChild(
        configuration: ChildConfiguration,
        context: ComponentContext,
    ): BaseComponent =
        when (configuration) {
            is ChildConfiguration.Search -> searchFactory.create(context, searchNews.endpoint)
            is ChildConfiguration.Weather -> weatherFactory.create(context, configuration.city, weatherNews.endpoint)
        }

    private fun openWeather(city: City) {
        if (stack.value.active.configuration is ChildConfiguration.Search) {
            navigation.push(ChildConfiguration.Weather(city))
        }
    }

    private fun closeWeather() {
        if (stack.value.active.configuration is ChildConfiguration.Weather) {
            navigation.pop()
        }
    }

    @Composable
    fun Render() {
        val children by stack.subscribeAsState()
        Children(stack = children, animation = stackAnimation(slide())) {
            it.instance.Render()
        }
    }

    // Preserve previous Decompose route names and branch keys when reading saved navigation.
    @Serializable
    @SerialName("actron.example.weather.app.DefaultWeatherRootComponent.ChildConfiguration")
    private sealed interface ChildConfiguration {
        @Serializable
        @SerialName("actron.example.weather.app.DefaultWeatherRootComponent.ChildConfiguration.Search")
        data class Search(
            val branch: Long = 0,
        ) : ChildConfiguration

        @Serializable
        @SerialName("actron.example.weather.app.DefaultWeatherRootComponent.ChildConfiguration.Weather")
        data class Weather(
            val city: City,
            val branch: Long = 0,
        ) : ChildConfiguration
    }
}
