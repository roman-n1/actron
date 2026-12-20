package actron.example.weather.app.debug

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application

internal object OfflineWeatherDemoInspector {
    @JvmStatic
    fun main(args: Array<String>) {
        require(args.isEmpty())
        application {
            Window(onCloseRequest = ::exitApplication, title = "Weather Inspector (offline demo)") {
                MaterialTheme { OfflineWeatherDemoWindow() }
            }
        }
    }
}

@Composable
internal fun OfflineWeatherDemoWindow() {
    var running by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().padding(12.dp)) {
        Text("Offline demo · synthetic data · no network")
        if (running) {
            RunningOfflineWeatherDemo(onStop = { running = false })
        } else {
            Button(onClick = { running = true }) { Text("Start demo") }
        }
    }
}

@Composable
private fun RunningOfflineWeatherDemo(onStop: () -> Unit) {
    val scope = rememberCoroutineScope()
    val session = remember(scope) { OfflineWeatherDemoSession(scope) }
    var attachment by remember { mutableStateOf<OfflineViewerAttachment?>(null) }
    var status by remember { mutableStateOf<OfflineObservationViewStatus>(OfflineObservationViewStatus.Disconnected) }
    var searchStarted by remember { mutableStateOf(false) }
    var responseSent by remember { mutableStateOf(false) }
    val requests by session.requests.collectAsState()
    DisposableEffect(session) { onDispose(session::close) }
    LaunchedEffect(session) {
        session.start()
        session.watch { attachment?.let { status = session.read(it) } }
    }

    Text("Synthetic scenario")
    Row {
        Button(
            enabled = !searchStarted,
            onClick = {
                searchStarted = true
                session.runSyntheticSearch()
            },
        ) { Text("Run synthetic search") }
        Button(
            enabled = requests > 0 && !responseSent,
            onClick = {
                responseSent = true
                session.finishSyntheticSearch()
            },
        ) { Text("Complete fake response") }
        Button(onClick = onStop) { Text("Stop demo") }
    }
    Text("Requests: $requests")

    Text("Read-only viewer")
    val current = attachment
    if (current == null) {
        Button(onClick = {
            val next = session.attach()
            attachment = next
            status = session.read(next)
        }) { Text("Attach viewer") }
    } else {
        Button(onClick = {
            session.detach(current)
            attachment = null
            status = OfflineObservationViewStatus.Disconnected
        }) { Text("Detach viewer") }
    }
    val display =
        when (val value = status) {
            OfflineObservationViewStatus.Disconnected -> "Disconnected"
            OfflineObservationViewStatus.Waiting -> "Waiting for first commit"
            is OfflineObservationViewStatus.Following -> "${value.latest.name} · skipped: ${value.missed}"
        }
    Text(display, Modifier.testTag("offline-weather-viewer"))
}
