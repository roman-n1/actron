package actron.example.weather.app.debug

import androidx.compose.runtime.Composable

/** Optional action in the demo's already-redacted preview, supplied only by Android debug. */
typealias WeatherShareExtra = @Composable (start: (WeatherShareSender) -> Unit) -> Unit

fun interface WeatherShareSender {
    suspend fun write(frozenRecording: ByteArray): WeatherShareDelivery
}

enum class WeatherShareDelivery {
    Written,
    Unavailable,
}
