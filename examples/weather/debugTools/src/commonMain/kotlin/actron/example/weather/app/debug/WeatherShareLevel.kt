package actron.example.weather.app.debug

/** Strict is the existing protected share contract. Other choices are local files only. */
internal enum class WeatherShareLevel {
    Strict,
    HiddenCities,
    CityAliases,
    RetainCityNames,
}
