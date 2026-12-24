package actron.example.weather.app.debug

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf

/** Optional action in the demo's already-redacted preview, supplied only by explicit platform debug hosts. */
typealias WeatherShareExtra = @Composable (start: (WeatherShareSender) -> Unit) -> Unit

fun interface WeatherShareSender {
    suspend fun write(frozenRecording: ByteArray): WeatherShareDelivery
}

enum class WeatherShareDelivery {
    Written,
    Unavailable,
}

internal enum class WeatherShareChannel {
    Usb,
    Simulator,
}

internal val LocalWeatherShareChannel = staticCompositionLocalOf { WeatherShareChannel.Usb }
