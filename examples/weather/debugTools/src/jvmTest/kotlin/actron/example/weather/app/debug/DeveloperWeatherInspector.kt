package actron.example.weather.app.debug

import actron.timetravel.compose.HistoryRecordingPanel
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.Base64

internal enum class DeveloperWeatherReceiveWork {
    Started,
    Stopped,
}

private sealed interface InspectorView {
    data object Idle : InspectorView

    data class Receiving(
        val receiver: DeveloperWeatherReceiver,
        val pairingCode: String,
    ) : InspectorView

    data class Opened(
        val imported: ImportedWeatherRecording,
    ) : InspectorView

    data class Rejected(
        val reason: RemoteWeatherFrame.Rejected,
    ) : InspectorView

    data object Unavailable : InspectorView
}

/** The window owns the current session; only its dispatcher can install a view. */
private class InspectorControls {
    var view: InspectorView by mutableStateOf(InspectorView.Idle)
        private set

    fun start() {
        close()
        try {
            val receiver = DeveloperWeatherReceiver.open()
            val proof: String = Base64.getUrlEncoder().withoutPadding().encodeToString(receiver.copyProof())
            view = InspectorView.Receiving(receiver, "aw1:${receiver.port}:$proof")
        } catch (_: IOException) {
            view = InspectorView.Unavailable
        }
    }

    fun close() {
        val current = view
        view = InspectorView.Idle
        if (current is InspectorView.Receiving) current.receiver.close()
    }

    suspend fun receive(
        current: InspectorView.Receiving,
        onWork: (DeveloperWeatherReceiveWork) -> Unit,
    ) {
        try {
            withContext(Dispatchers.IO) {
                try {
                    current.receiver.receive { onWork(DeveloperWeatherReceiveWork.Started) }
                } finally {
                    onWork(DeveloperWeatherReceiveWork.Stopped)
                }
            }
            if (view !== current) return
            view =
                when (val frame = current.receiver.take()) {
                    is RemoteWeatherFrame.Accepted -> InspectorView.Opened(ImportedWeatherRecording("USB snapshot", frame.recording))
                    is RemoteWeatherFrame.Rejected -> InspectorView.Rejected(frame)
                }
        } finally {
            current.receiver.close()
        }
    }
}

fun main() =
    application {
        Window(onCloseRequest = ::exitApplication, title = "Weather Inspector (developer)") {
            MaterialTheme { DeveloperWeatherWindow() }
        }
    }

@Composable
internal fun DeveloperWeatherWindow(
    onWork: (DeveloperWeatherReceiveWork) -> Unit = {},
    onOpened: (ImportedWeatherRecording) -> Unit = {},
) {
    val controls = remember { InspectorControls() }
    DisposableEffect(controls) {
        onDispose(controls::close)
    }
    Column(Modifier.fillMaxSize().padding(12.dp)) {
        when (val view = controls.view) {
            InspectorView.Idle -> {
                ReceiveButton(controls)
            }

            InspectorView.Unavailable -> {
                Text("No redacted recording received.")
                ReceiveButton(controls)
            }

            is InspectorView.Rejected -> {
                Text("No redacted recording received.", Modifier.testTag("developer-weather-rejected-${view.reason.name}"))
                ReceiveButton(controls)
            }

            is InspectorView.Receiving -> {
                LaunchedEffect(view) { controls.receive(view, onWork) }
                Text("One redacted snapshot · IPv4 loopback · expires in 90 seconds")
                SelectionContainer { Text(view.pairingCode, Modifier.testTag("developer-weather-pairing")) }
                Button(onClick = controls::close) { Text("Cancel receive") }
            }

            is InspectorView.Opened -> {
                Row {
                    Button(onClick = controls::close) { Text("Close recording") }
                    ReceiveButton(controls)
                }
                LaunchedEffect(view.imported) { onOpened(view.imported) }
                key(view.imported) {
                    HistoryRecordingPanel(view.imported.recording, view.imported.panel, Modifier.weight(1f), WeatherRecording::graph)
                }
            }
        }
    }
}

@Composable
private fun ReceiveButton(controls: InspectorControls) {
    Button(onClick = controls::start) { Text("Receive one snapshot") }
}
