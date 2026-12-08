package actron.example.weather.android

import actron.example.weather.feature.cities.data.LocalCitySearchRepository
import actron.example.weather.feature.cities.data.OpenMeteoCitySearchRepository
import actron.example.weather.feature.cities.domain.CitySearchRepository
import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import io.ktor.client.HttpClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

private const val TAG = "ActronWeatherFixture"
private const val KEY = "calls"

internal fun Context.androidCitySearch(client: HttpClient): CitySearchRepository {
    val preferences: SharedPreferences = checkNotNull(getSharedPreferences(TAG, Context.MODE_PRIVATE))
    Log.i(TAG, "startup=${preferences.getInt(KEY, 0)}")
    val online = OpenMeteoCitySearchRepository(client)
    return CitySearchRepository { query ->
        if (query != "Lisb") return@CitySearchRepository online.search(query)
        val call =
            withContext(Dispatchers.IO) {
                synchronized(preferences) {
                    val next = preferences.getInt(KEY, 0) + 1
                    check(preferences.edit().putInt(KEY, next).commit())
                    next
                }
            }
        Log.i(TAG, "search=$call")
        check(call <= 2)
        if (call == 1) throw IOException("Controlled first search failure")
        LocalCitySearchRepository.search(query)
    }
}
