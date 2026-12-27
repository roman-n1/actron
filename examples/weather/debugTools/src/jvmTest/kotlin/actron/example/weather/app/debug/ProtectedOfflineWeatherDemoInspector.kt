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

internal object ProtectedOfflineWeatherDemoInspector {
    @JvmStatic
    fun main(args: Array<String>) {
        require(args.isEmpty())
        application {
            Window(onCloseRequest = ::exitApplication, title = "Weather Inspector (protected local demo)") {
                MaterialTheme { ProtectedOfflineWeatherDemoWindow() }
            }
        }
    }
}

@Composable
internal fun ProtectedOfflineWeatherDemoWindow() {
    var running by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().padding(12.dp)) {
        Text("Protected local demo · synthetic data · loopback TLS only")
        if (running) {
            RunningProtectedDemo(onStop = { running = false })
        } else {
            Button(onClick = { running = true }) { Text("Start protected demo") }
        }
    }
}

@Composable
private fun RunningProtectedDemo(onStop: () -> Unit) {
    val scope = rememberCoroutineScope()
    val session = remember(scope) { OfflineWeatherDemoSession(scope) }
    var searchStarted by remember { mutableStateOf(false) }
    var responseSent by remember { mutableStateOf(false) }
    var requestNumber by remember { mutableStateOf(0) }
    val requests by session.requests.collectAsState()
    DisposableEffect(session) { onDispose(session::close) }
    LaunchedEffect(session) { session.start() }

    Row {
        if (searchStarted) {
            Text("Search started")
        } else {
            Button(onClick = {
                searchStarted = true
                session.runSyntheticSearch()
            }) { Text("Run synthetic search") }
        }
        if (requests > 0) {
            if (responseSent) {
                Text("Response completed")
            } else {
                Button(onClick = {
                    responseSent = true
                    session.finishSyntheticSearch()
                }) { Text("Complete fake response") }
            }
        }
        Button(onClick = onStop) { Text("Stop demo") }
    }
    Text("Requests: $requests")
    if (requestNumber == 0) {
        Button(onClick = { requestNumber++ }) { Text("Request protected viewer") }
    } else {
        ProtectedViewerPanel(session, requestNumber, onReconnect = { requestNumber++ })
    }
}

@Composable
private fun ProtectedViewerPanel(
    session: OfflineWeatherDemoSession,
    requestNumber: Int,
    onReconnect: () -> Unit,
) {
    val peer = remember(session, requestNumber) { ProtectedOfflineWeatherDemoPeer() }
    val status by peer.status.collectAsState()
    DisposableEffect(peer) { onDispose(peer::close) }
    LaunchedEffect(peer) { peer.run(session) }

    when (val current = status) {
        ProtectedDemoViewerStatus.Connecting -> {
            Text("Connecting")
        }

        ProtectedDemoViewerStatus.AwaitingApproval -> {
            Text("Allow authenticated local viewer to read synthetic phases?")
            Row {
                Button(onClick = peer::approve) { Text("Allow protected viewer") }
                Button(onClick = peer::close) { Text("Cancel request") }
            }
            Text("Disconnected", Modifier.testTag("protected-weather-viewer"))
        }

        is ProtectedDemoViewerStatus.Attached -> {
            Text(protectedViewerLabel(current.observation), Modifier.testTag("protected-weather-viewer"))
            Button(onClick = peer::close) { Text("Detach viewer") }
        }

        ProtectedDemoViewerStatus.Disconnected -> {
            Text("Disconnected", Modifier.testTag("protected-weather-viewer"))
            Button(onClick = onReconnect) { Text("Request protected viewer") }
        }

        ProtectedDemoViewerStatus.Failed -> {
            Text("Local connection failed")
            Button(onClick = onReconnect) { Text("Request protected viewer") }
        }
    }
}

private fun protectedViewerLabel(status: OfflineObservationViewStatus): String =
    when (status) {
        OfflineObservationViewStatus.Disconnected -> "Disconnected"
        OfflineObservationViewStatus.Waiting -> "Waiting for first commit"
        is OfflineObservationViewStatus.Following -> "${status.latest.name} · skipped: ${status.missed}"
    }
