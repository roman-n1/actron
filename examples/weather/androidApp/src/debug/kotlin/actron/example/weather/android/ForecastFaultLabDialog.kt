package actron.example.weather.android

import actron.example.weather.core.domain.City
import actron.example.weather.core.mvi.RequestFailure
import actron.example.weather.feature.currentweather.presentation.CurrentWeatherAction
import actron.example.weather.feature.currentweather.presentation.CurrentWeatherState
import actron.example.weather.feature.weather.domain.WeatherReading
import actron.example.weather.feature.weather.domain.WeatherRepository
import actron.statechart.machine.MachineStore
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import kotlin.time.Duration.Companion.seconds

/** Leaving the live Inspector disposes this slot, including its optional sandbox. */
@Composable
internal fun ForecastFaultLabAction(repository: WeatherRepository) {
    var open by remember { mutableStateOf(false) }
    TextButton(onClick = { open = true }, modifier = Modifier.testTag("forecast-fault-open")) {
        Text("Forecast fault lab")
    }
    if (open) ForecastFaultLabDialog(repository) { open = false }
}

@Composable
private fun ForecastFaultLabDialog(
    repository: WeatherRepository,
    onClose: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val city = remember { City("Paris", 48.8566, 2.3522) }
    val lab = remember(repository) { ForecastFaultLab(repository) }
    val store =
        remember(lab, scope, city) {
            MachineStore(lab.machine, CurrentWeatherState.Ready(city), lab.handler, scope)
        }
    DisposableEffect(store) {
        store.start()
        onDispose { store.close() }
    }
    val rule by lab.rule.collectAsState()
    val snapshot by store.state.collectAsState()
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Forecast fault lab (sandbox)") },
        text = {
            Column {
                Text("Debug only • Paris • 2 s timeout")
                Text("Rule: ${faultLabel(rule)}", Modifier.testTag("forecast-fault-rule"))
                Text("State: ${forecastLabel(snapshot.context)}")
                TextButton(onClick = { lab.select(ForecastFault.Offline) }) { Text("Simulate offline") }
                TextButton(onClick = { lab.select(ForecastFault.Delayed(3.seconds)) }) { Text("Delay 3 s") }
                TextButton(onClick = {
                    lab.select(ForecastFault.Prepared(WeatherReading(city, 18.0, 17.0, 2.0, 0, "12:00")))
                }) { Text("Use sample reply") }
                TextButton(onClick = lab::reset) { Text("Reset rule for next load") }
            }
        },
        confirmButton = {
            TextButton(
                enabled = canLoadForecast(snapshot.context),
                onClick = { store.dispatch(CurrentWeatherAction.Refresh) },
            ) { Text("Load / retry") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Close") } },
    )
}

private fun faultLabel(rule: ForecastFault): String =
    when (rule) {
        ForecastFault.PassThrough -> "Normal read"
        ForecastFault.Offline -> "Offline"
        is ForecastFault.Delayed -> "Delay ${rule.duration}"
        is ForecastFault.Prepared -> "Sample reply"
    }

private fun forecastLabel(state: CurrentWeatherState): String =
    when (state) {
        is CurrentWeatherState.Ready -> {
            "Ready"
        }

        is CurrentWeatherState.Loading -> {
            "Loading"
        }

        is CurrentWeatherState.Success -> {
            "Loaded ${state.reading.temperature} °C"
        }

        is CurrentWeatherState.Error -> {
            when (val cause = state.cause) {
                is RequestFailure.Unavailable -> cause.message
            }
        }
    }

private fun canLoadForecast(state: CurrentWeatherState): Boolean = state !is CurrentWeatherState.Loading
