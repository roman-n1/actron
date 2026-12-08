package actron.example.weather.android

import actron.example.weather.feature.cities.data.OpenMeteoCitySearchRepository
import actron.example.weather.feature.cities.domain.CitySearchRepository
import android.content.Context
import io.ktor.client.HttpClient

internal fun Context.androidCitySearch(client: HttpClient): CitySearchRepository = OpenMeteoCitySearchRepository(client)
