@file:OptIn(com.arkivanov.decompose.DelicateDecomposeApi::class)

package actron.example.weather.app.root

import actron.example.weather.app.assembly.DefaultCitySearchComponentFactory
import actron.example.weather.app.assembly.DefaultCityWeatherComponentFactory
import actron.example.weather.core.component.BaseComponent
import actron.example.weather.core.domain.City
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
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

class WeatherRootComponent(
    componentContext: ComponentContext,
    private val searchFactory: DefaultCitySearchComponentFactory,
    private val weatherFactory: DefaultCityWeatherComponentFactory,
) {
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

    private fun createChild(
        configuration: ChildConfiguration,
        context: ComponentContext,
    ): BaseComponent =
        when (configuration) {
            is ChildConfiguration.Search -> searchFactory.create(context, ::openWeather)
            is ChildConfiguration.Weather -> weatherFactory.create(context, configuration.city, ::closeWeather)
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
