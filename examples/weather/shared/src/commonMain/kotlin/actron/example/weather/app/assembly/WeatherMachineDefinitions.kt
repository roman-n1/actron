package actron.example.weather.app.assembly

import actron.decompose.session.SessionMachine
import actron.decompose.session.restorable
import actron.example.weather.feature.currentweather.presentation.CurrentWeatherMachine
import actron.example.weather.feature.hourlyforecast.presentation.HourlyForecastMachine
import actron.example.weather.feature.weather.domain.HourlyForecastRepository
import actron.example.weather.feature.weather.domain.WeatherRepository
import actron.example.weather.feature.weather.presentation.CityWeatherMachine
import actron.example.weather.feature.weatheradvice.presentation.WeatherAdviceMachine

class WeatherMachineDefinitions(
    currentRepository: WeatherRepository,
    hourlyRepository: HourlyForecastRepository,
) {
    val screen = CityWeatherMachine.create().restorable()
    val current = CurrentWeatherMachine.create(currentRepository).restorable()
    val hourly = HourlyForecastMachine.create(hourlyRepository).restorable()
    val advice = WeatherAdviceMachine.create(currentRepository).restorable()

    val all: List<SessionMachine<*, *, *, *>> get() = listOf(screen, current, hourly, advice)
}
