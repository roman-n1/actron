package actron.example.weather.app.debug

import actron.example.weather.debug.resources.Res
import actron.example.weather.debug.resources.back_to_session
import actron.example.weather.debug.resources.cancel_share
import actron.example.weather.debug.resources.export
import actron.example.weather.debug.resources.import
import actron.example.weather.debug.resources.ios_simulator_share_unavailable
import actron.example.weather.debug.resources.o_k
import actron.example.weather.debug.resources.recording_error
import actron.example.weather.debug.resources.redacted_share
import actron.example.weather.debug.resources.redacted_share_notice
import actron.example.weather.debug.resources.redacted_share_status
import actron.example.weather.debug.resources.save_redacted_share
import actron.example.weather.debug.resources.select_recording
import actron.example.weather.debug.resources.usb_share_unavailable
import actron.example.weather.debug.resources.usb_share_written
import actron.example.weather.feature.cities.presentation.*
import actron.example.weather.feature.weather.presentation.*
import actron.timetravel.*
import actron.timetravel.compose.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

class ImportedWeatherRecording(
    val name: String,
    val recording: HistoryRecording<WeatherRecordingFrame>,
) {
    val panel =
        HistoryPanelState<WeatherRecordingFrame>().apply {
            HistoryTimeline
                .fromRecording(recording)
                .entries.value
                .firstOrNull()
                ?.let(::select)
        }
}

internal sealed interface WeatherShareNotice {
    data object Hidden : WeatherShareNotice

    data class Finished(
        val result: WeatherShareDelivery,
    ) : WeatherShareNotice
}

internal sealed interface WeatherSharePreview {
    data object Closed : WeatherSharePreview

    data class Open(
        val prepared: PreparedWeatherShare,
    ) : WeatherSharePreview
}

/** A separate view session, never a WeatherHistory or a Decompose component. */
@Stable
class WeatherRecordingViewer {
    var imported: List<ImportedWeatherRecording> by mutableStateOf(emptyList())
        private set
    var message: String by mutableStateOf("")
        private set
    var busy: Boolean by mutableStateOf(false)
        private set

    internal var shareNotice: WeatherShareNotice by mutableStateOf(WeatherShareNotice.Hidden)
        private set

    internal var sharePreview: WeatherSharePreview by mutableStateOf(WeatherSharePreview.Closed)
        private set

    val canAccessFiles: Boolean get() = !busy && sharePreview == WeatherSharePreview.Closed

    private var generation = 0

    fun dismissMessage() {
        message = ""
    }

    internal fun dismissShareNotice() {
        shareNotice = WeatherShareNotice.Hidden
    }

    fun close() {
        dismissShareNotice()
        generation++
        busy = false
        imported = emptyList()
        cancelShare()
        message = ""
    }

    fun open(
        files: HistoryFiles,
        onOpened: () -> Unit = {},
    ) {
        if (!canAccessFiles) return
        busy = true
        message = ""
        val requestGeneration = generation
        files.open callback@{ result ->
            if (generation != requestGeneration) return@callback
            busy = false
            when (result) {
                is HistoryFileResult.Opened -> {
                    try {
                        val next = ImportedWeatherRecording(result.name, WeatherRecording.import(result.bytes))
                        imported = listOf(next)
                        onOpened()
                    } catch (error: IllegalArgumentException) {
                        message = error.message.orEmpty()
                    }
                }

                is HistoryFileResult.Failed -> {
                    message = result.message
                }

                else -> {}
            }
        }
    }

    fun prepareShare(history: WeatherHistory) {
        if (!canAccessFiles) return
        message = ""
        try {
            val source =
                if (imported.isEmpty()) {
                    WeatherRecording.snapshot(history)
                } else {
                    imported.single().recording
                }
            sharePreview = WeatherSharePreview.Open(WeatherRecording.prepareShare(source))
        } catch (error: IllegalArgumentException) {
            message = error.message.orEmpty()
        }
    }

    fun cancelShare() {
        sharePreview = WeatherSharePreview.Closed
    }

    internal suspend fun sendPrepared(
        expected: PreparedWeatherShare,
        sender: WeatherShareSender,
    ) {
        val preview = sharePreview
        if (busy || preview !is WeatherSharePreview.Open || preview.prepared !== expected) return
        busy = true
        cancelShare()
        val requestGeneration = generation
        try {
            val result = sender.write(expected.bytes())
            if (generation == requestGeneration) shareNotice = WeatherShareNotice.Finished(result)
        } finally {
            if (generation == requestGeneration) busy = false
        }
    }

    fun save(files: HistoryFiles) {
        if (busy) return
        val preview = sharePreview
        if (preview !is WeatherSharePreview.Open) return
        busy = true
        cancelShare()
        val requestGeneration = generation
        files.save(WEATHER_SHARE_FILENAME, preview.prepared.bytes()) callback@{ result ->
            if (generation != requestGeneration) return@callback
            busy = false
            if (result is HistoryFileResult.Failed) message = result.message
        }
    }
}

@Composable
internal fun WeatherRecordingScreen(
    imported: ImportedWeatherRecording,
    onSettings: () -> Unit = {},
) {
    val selection = imported.panel.selection
    if (selection.isEmpty()) {
        Text(stringResource(resource = Res.string.select_recording), Modifier.padding(24.dp))
    } else {
        WeatherPreview(selection.single().snapshot.screen, onSettings)
    }
}

@Composable
internal fun WeatherPreview(
    screen: WeatherDisplay,
    onSettings: () -> Unit,
) {
    when (screen) {
        is WeatherDisplay.Search -> CitySearchScreen(uiState = screen.state.toUiState(CitySearchControls.ReadOnly), onIntent = {}, settingsAction = { WeatherSettingsButton(onSettings) })
        is WeatherDisplay.Weather -> CityWeatherScreen(screen.state.toUiState(enabled = false), onIntent = {})
    }
}

@Composable
internal fun RowScope.RecordingActions(
    viewer: WeatherRecordingViewer,
    files: HistoryFiles,
    history: WeatherHistory,
    shareExtra: WeatherShareExtra,
) {
    val scope = rememberCoroutineScope()
    TextButton({ viewer.open(files) }, enabled = viewer.canAccessFiles, modifier = Modifier.testTag("recording-open")) {
        FileDirectionIcon(importing = true)
        Spacer(Modifier.width(4.dp))
        Text(stringResource(resource = Res.string.import))
    }
    TextButton({ viewer.prepareShare(history) }, enabled = viewer.canAccessFiles, modifier = Modifier.testTag("recording-save")) {
        FileDirectionIcon(importing = false)
        Spacer(Modifier.width(4.dp))
        Text(stringResource(resource = Res.string.export))
    }
    if (viewer.imported.isNotEmpty()) {
        TextButton({ viewer.close() }, modifier = Modifier.testTag("recording-close")) { Text(stringResource(resource = Res.string.back_to_session)) }
    }
    when (val preview = viewer.sharePreview) {
        WeatherSharePreview.Closed -> {
            Unit
        }

        is WeatherSharePreview.Open -> {
            WeatherSharePreviewDialog(preview.prepared, files, viewer) {
                shareExtra { sender -> scope.launch { viewer.sendPrepared(preview.prepared, sender) } }
            }
        }
    }
    when (val notice = viewer.shareNotice) {
        WeatherShareNotice.Hidden -> Unit
        is WeatherShareNotice.Finished -> WeatherShareNoticeDialog(notice.result, viewer::dismissShareNotice)
    }
    if (viewer.message.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = viewer::dismissMessage,
            title = { Text(stringResource(resource = Res.string.recording_error)) },
            text = { Text(viewer.message, Modifier.testTag("recording-error")) },
            confirmButton = { TextButton(viewer::dismissMessage) { Text(stringResource(resource = Res.string.o_k)) } },
        )
    }
}

@Composable
private fun WeatherShareNoticeDialog(
    result: WeatherShareDelivery,
    dismiss: () -> Unit,
) {
    val text =
        when (result) {
            WeatherShareDelivery.Written -> {
                Res.string.usb_share_written
            }

            WeatherShareDelivery.Unavailable -> {
                when (LocalWeatherShareChannel.current) {
                    WeatherShareChannel.Usb -> Res.string.usb_share_unavailable
                    WeatherShareChannel.Simulator -> Res.string.ios_simulator_share_unavailable
                }
            }
        }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(Res.string.redacted_share_status)) },
        text = { Text(stringResource(text)) },
        confirmButton = { TextButton(dismiss) { Text(stringResource(Res.string.o_k)) } },
    )
}

@Composable
private fun FileDirectionIcon(importing: Boolean) {
    val color = LocalContentColor.current
    androidx.compose.foundation.Canvas(Modifier.size(18.dp)) {
        val stroke = 1.6.dp.toPx()

        fun point(
            x: Float,
            y: Float,
        ) = androidx.compose.ui.geometry
            .Offset(x * size.width, y * size.height)
        val tip = if (importing) 0.65f else 0.15f
        val tail = if (importing) 0.15f else 0.65f
        val side = if (importing) tip - 0.2f else tip + 0.2f
        drawLine(color, point(0.5f, tail), point(0.5f, tip), stroke)
        drawLine(color, point(0.3f, side), point(0.5f, tip), stroke)
        drawLine(color, point(0.7f, side), point(0.5f, tip), stroke)
        drawLine(color, point(0.15f, 0.65f), point(0.15f, 0.85f), stroke)
        drawLine(color, point(0.15f, 0.85f), point(0.85f, 0.85f), stroke)
        drawLine(color, point(0.85f, 0.85f), point(0.85f, 0.65f), stroke)
    }
}

@Composable
private fun WeatherSharePreviewDialog(
    prepared: PreparedWeatherShare,
    files: HistoryFiles,
    viewer: WeatherRecordingViewer,
    shareExtra: @Composable () -> Unit,
) {
    val lines =
        remember(prepared) {
            prepared.text
                .lineSequence()
                .flatMap { if (it.isEmpty()) sequenceOf("") else it.chunked(512).asSequence() }
                .toList()
        }
    AlertDialog(
        onDismissRequest = viewer::cancelShare,
        title = { Text(stringResource(Res.string.redacted_share)) },
        text = {
            Column {
                Text(stringResource(Res.string.redacted_share_notice))
                LazyColumn(Modifier.heightIn(max = 300.dp).testTag("recording-share-preview")) {
                    items(lines) { line -> Text(line, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace) }
                }
                shareExtra()
            }
        },
        confirmButton = {
            TextButton({ viewer.save(files) }, modifier = Modifier.testTag("recording-share-confirm")) {
                Text(stringResource(Res.string.save_redacted_share))
            }
        },
        dismissButton = {
            TextButton(viewer::cancelShare) { Text(stringResource(Res.string.cancel_share)) }
        },
    )
}
