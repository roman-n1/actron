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

private enum class OfflineDemoMode {
    Stopped,
    ObservationOnly,
    QaTypedCapture,
}

@Composable
internal fun OfflineWeatherDemoWindow(files: HistoryFiles = rememberHistoryFiles()) {
    var mode by remember { mutableStateOf(OfflineDemoMode.Stopped) }
    Column(Modifier.fillMaxSize().padding(12.dp)) {
        Text("Offline demo · synthetic data · no network")
        if (mode == OfflineDemoMode.Stopped) {
            Button(onClick = { mode = OfflineDemoMode.ObservationOnly }) { Text("Start demo") }
            Text("QA typed recording captures original synthetic inputs and states. It is not the redacted view-only history. Local file only; no automatic sending.")
            Button(onClick = { mode = OfflineDemoMode.QaTypedCapture }) { Text("Start QA typed recording") }
        } else {
            RunningOfflineWeatherDemo(mode == OfflineDemoMode.QaTypedCapture, files, onStop = { mode = OfflineDemoMode.Stopped })
        }
    }
}

private sealed interface DemoViewer {
    data object Detached : DemoViewer

    data class AwaitingConfirmation(
        val request: OfflineViewerRequest,
    ) : DemoViewer

    data class Attached(
        val key: OfflineViewerAttachment,
        val status: OfflineObservationViewStatus,
    ) : DemoViewer
}

@Composable
private fun RunningOfflineWeatherDemo(
    recordTyped: Boolean,
    files: HistoryFiles,
    onStop: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val session = remember(scope, recordTyped) { OfflineWeatherDemoSession(scope, recordTyped) }
    val typedFlow = remember(session) { OfflineTypedExportFlow(session::prepareTypedExport) }
    var viewer by remember { mutableStateOf<DemoViewer>(DemoViewer.Detached) }
    var searchStarted by remember { mutableStateOf(false) }
    var responseSent by remember { mutableStateOf(false) }
    val requests by session.requests.collectAsState()
    val typedPreviewReady by session.typedPreviewReady.collectAsState()
    DisposableEffect(session, typedFlow) {
        onDispose {
            typedFlow.close()
            session.close()
        }
    }
    LaunchedEffect(session) {
        session.start()
        session.watch {
            val current = viewer
            if (current is DemoViewer.Attached) viewer = current.copy(status = session.read(current.key))
        }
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
    if (recordTyped) TypedQaExportControls(typedFlow, files, typedPreviewReady)

    Text("Read-only viewer · latest observed phase")
    val status =
        when (val current = viewer) {
            DemoViewer.Detached -> {
                Button(onClick = {
                    viewer =
                        when (val result = session.requestViewer()) {
                            is OfflineViewerRequestResult.Pending -> DemoViewer.AwaitingConfirmation(result.request)
                            else -> DemoViewer.Detached
                        }
                }) { Text("Request viewer") }
                OfflineObservationViewStatus.Disconnected
            }

            is DemoViewer.AwaitingConfirmation -> {
                Text("Allow this local viewer to read synthetic search phases?")
                Row {
                    Button(onClick = {
                        viewer =
                            when (val result = session.allowViewer(current.request)) {
                                is OfflineViewerAttachResult.Attached -> DemoViewer.Attached(result.key, session.read(result.key))
                                OfflineViewerAttachResult.Denied -> DemoViewer.Detached
                            }
                    }) { Text("Allow viewer") }
                    Button(onClick = {
                        session.cancelViewer(current.request)
                        viewer = DemoViewer.Detached
                    }) { Text("Cancel request") }
                }
                OfflineObservationViewStatus.Disconnected
            }

            is DemoViewer.Attached -> {
                Button(onClick = {
                    session.detach(current.key)
                    viewer = DemoViewer.Detached
                }) { Text("Detach viewer") }
                current.status
            }
        }
    val display =
        when (val value = status) {
            OfflineObservationViewStatus.Disconnected -> "Disconnected"
            OfflineObservationViewStatus.Waiting -> "Waiting for first commit"
            is OfflineObservationViewStatus.Following -> "${value.latest.name} · skipped: ${value.missed}"
        }
    Text(display, Modifier.testTag("offline-weather-viewer"))
}

@Composable
private fun TypedQaExportControls(
    flow: OfflineTypedExportFlow,
    files: HistoryFiles,
    hasSearch: Boolean,
) {
    val state by flow.state.collectAsState()
    Text("QA typed recording · synthetic data · local only")
    when (val current = state) {
        TypedQaExportState.Idle -> {
            Button(enabled = hasSearch, onClick = flow::preview) { Text("Preview typed recording") }
        }

        is TypedQaExportState.Preview -> {
            Text("Selected snapshot: ${current.prepared.phase} · ${current.prepared.steps} steps · ${current.prepared.byteCount} bytes", Modifier.testTag("qa-typed-selected"))
            Text("Typed file retains original synthetic inputs and states, unlike redacted view-only history. Confirm to choose one local file; nothing is sent.")
            Row {
                Button(onClick = flow::cancel) { Text("Cancel typed export") }
                Button(onClick = {
                    flow.confirm { name, bytes, finish ->
                        files.save(name, bytes) { result ->
                            finish(
                                when (result) {
                                    HistoryFileResult.Saved -> TypedLocalSaveResult.Saved
                                    HistoryFileResult.Cancelled -> TypedLocalSaveResult.Cancelled
                                    else -> TypedLocalSaveResult.Failed
                                },
                            )
                        }
                    }
                }) { Text("Choose local file and save") }
            }
        }

        TypedQaExportState.Saving -> {
            Text("Saving selected typed recording…")
        }

        is TypedQaExportState.Finished -> {
            Text(
                when (current.result) {
                    TypedLocalSaveResult.Saved -> "Typed recording saved locally"
                    TypedLocalSaveResult.Cancelled -> "Local save cancelled"
                    TypedLocalSaveResult.Failed -> "Typed recording not saved"
                },
            )
            Button(enabled = hasSearch, onClick = flow::preview) { Text("Preview typed recording") }
        }

        TypedQaExportState.Closed -> {
            Unit
        }
    }
}
