package actron.example.weather.app.debug

import actron.example.weather.core.presentation.WeatherText
import actron.example.weather.debug.resources.Res
import actron.example.weather.debug.resources.aliased_cities_share_notice
import actron.example.weather.debug.resources.back_to_session
import actron.example.weather.debug.resources.cancel_share
import actron.example.weather.debug.resources.export
import actron.example.weather.debug.resources.hidden_cities_share_notice
import actron.example.weather.debug.resources.import
import actron.example.weather.debug.resources.ios_simulator_share_unavailable
import actron.example.weather.debug.resources.o_k
import actron.example.weather.debug.resources.privacy_aliases
import actron.example.weather.debug.resources.privacy_hidden
import actron.example.weather.debug.resources.privacy_retain
import actron.example.weather.debug.resources.privacy_strict
import actron.example.weather.debug.resources.recording_error
import actron.example.weather.debug.resources.redacted_share
import actron.example.weather.debug.resources.redacted_share_notice
import actron.example.weather.debug.resources.redacted_share_status
import actron.example.weather.debug.resources.retained_cities_share_notice
import actron.example.weather.debug.resources.save_diagnostic_share
import actron.example.weather.debug.resources.save_redacted_share
import actron.example.weather.debug.resources.select_recording
import actron.example.weather.debug.resources.selected_diagnostic_copy
import actron.example.weather.debug.resources.strict_results_hidden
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
    internal val strictProjection = isStrictWeatherProjection(recording)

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
        val source: HistoryRecording<WeatherRecordingFrame>,
    ) : WeatherSharePreview {
        val levels = if (isStrictWeatherProjection(source)) listOf(WeatherShareLevel.Strict) else WeatherShareLevel.entries.toList()
    }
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
            sharePreview = WeatherSharePreview.Open(WeatherRecording.prepareShare(source), source)
        } catch (error: IllegalArgumentException) {
            message = error.message.orEmpty()
        }
    }

    internal fun selectShareLevel(level: WeatherShareLevel) {
        val preview = sharePreview
        if (busy || preview !is WeatherSharePreview.Open || level !in preview.levels) return
        try {
            sharePreview = WeatherSharePreview.Open(WeatherRecording.prepareShare(preview.source, level), preview.source)
        } catch (_: IllegalArgumentException) {
            cancelShare()
            message = "Cannot prepare recording for sharing"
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
        if (busy || preview !is WeatherSharePreview.Open) return
        if (preview.prepared !== expected || expected.level != WeatherShareLevel.Strict) return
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
        files.save(preview.prepared.fileName, preview.prepared.bytes()) callback@{ result ->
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
        WeatherPreview(selection.single().snapshot.screen, onSettings, imported.strictProjection)
    }
}

@Composable
internal fun WeatherPreview(
    screen: WeatherDisplay,
    onSettings: () -> Unit,
    strictProjection: Boolean = false,
) {
    when (screen) {
        is WeatherDisplay.Search -> CitySearchScreen(uiState = screen.state.toRecordingUiState(strictProjection), onIntent = {}, settingsAction = { WeatherSettingsButton(onSettings) })
        is WeatherDisplay.Weather -> CityWeatherScreen(screen.state.toUiState(enabled = false), onIntent = {})
    }
}

internal fun CitySearchState.toRecordingUiState(strictProjection: Boolean): CitySearchUiState {
    val display = toUiState(CitySearchControls.ReadOnly)
    // An empty strict projection is not evidence that the actual search had no results.
    return if (strictProjection && this is CitySearchState.Success) {
        display.copy(messages = listOf(CitySearchMessage(WeatherText(Res.string.strict_results_hidden), "city-search-redacted")))
    } else {
        display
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
            WeatherSharePreviewDialog(preview.prepared, preview.levels, files, viewer) {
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
    levels: List<WeatherShareLevel>,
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
        title = { Text(stringResource(if (prepared.level == WeatherShareLevel.Strict) Res.string.redacted_share else Res.string.selected_diagnostic_copy)) },
        text = {
            Column {
                WeatherShareLevelPicker(prepared.level, levels, viewer::selectShareLevel)
                Text(stringResource(prepared.level.notice()))
                // Measure the fixed controls first. The byte preview must yield space on
                // compact screens and when the pairing keyboard reduces the available height.
                LazyColumn(Modifier.weight(1f, fill = false).heightIn(max = 300.dp).testTag("recording-share-preview")) {
                    items(lines) { line -> Text(line, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace) }
                }
                if (prepared.level == WeatherShareLevel.Strict) shareExtra()
            }
        },
        confirmButton = {
            TextButton({ viewer.save(files) }, modifier = Modifier.testTag("recording-share-confirm")) {
                Text(stringResource(if (prepared.level == WeatherShareLevel.Strict) Res.string.save_redacted_share else Res.string.save_diagnostic_share))
            }
        },
        dismissButton = {
            TextButton(viewer::cancelShare) { Text(stringResource(Res.string.cancel_share)) }
        },
    )
}

@Composable
private fun WeatherShareLevelPicker(
    selected: WeatherShareLevel,
    levels: List<WeatherShareLevel>,
    select: (WeatherShareLevel) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        TextButton({ expanded = true }, modifier = Modifier.testTag("recording-privacy-level")) {
            Text(stringResource(selected.label()))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            levels.forEach { level ->
                DropdownMenuItem(
                    text = { Text(stringResource(level.label())) },
                    onClick = {
                        expanded = false
                        select(level)
                    },
                    modifier = Modifier.testTag("recording-privacy-${level.name}"),
                )
            }
        }
    }
}

private fun WeatherShareLevel.label() =
    when (this) {
        WeatherShareLevel.Strict -> Res.string.privacy_strict
        WeatherShareLevel.HiddenCities -> Res.string.privacy_hidden
        WeatherShareLevel.CityAliases -> Res.string.privacy_aliases
        WeatherShareLevel.RetainCityNames -> Res.string.privacy_retain
    }

private fun WeatherShareLevel.notice() =
    when (this) {
        WeatherShareLevel.Strict -> Res.string.redacted_share_notice
        WeatherShareLevel.HiddenCities -> Res.string.hidden_cities_share_notice
        WeatherShareLevel.CityAliases -> Res.string.aliased_cities_share_notice
        WeatherShareLevel.RetainCityNames -> Res.string.retained_cities_share_notice
    }
