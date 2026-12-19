package actron.example.weather.android

import actron.example.weather.app.debug.WeatherShareDelivery
import actron.example.weather.app.debug.WeatherShareSender
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.PasswordVisualTransformation

@Composable
internal fun UsbWeatherShareAction(start: (WeatherShareSender) -> Unit) {
    var pairingCode by remember { mutableStateOf("") }
    OutlinedTextField(
        value = pairingCode,
        onValueChange = { pairingCode = it.take(53) },
        modifier = Modifier.testTag("usb-share-pairing"),
        label = { Text("Desktop pairing code") },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
    )
    TextButton(
        onClick = {
            val confirmedCode = pairingCode
            start(WeatherShareSender { bytes -> writeUsbWeather(confirmedCode, bytes).delivery() })
        },
        enabled = pairingCode.isNotBlank(),
        modifier = Modifier.testTag("usb-share-send"),
    ) {
        Text("Send redacted snapshot via USB")
    }
}

private fun UsbWeatherWrite.delivery(): WeatherShareDelivery =
    when (this) {
        UsbWeatherWrite.Written -> WeatherShareDelivery.Written
        UsbWeatherWrite.InvalidCode, UsbWeatherWrite.InvalidSize, UsbWeatherWrite.Unavailable -> WeatherShareDelivery.Unavailable
    }
