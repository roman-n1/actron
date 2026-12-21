package actron.example.weather.app.debug

import actron.example.weather.app.theme.WeatherTheme
import actron.example.weather.feature.cities.data.LocalCitySearchRepository
import actron.example.weather.feature.cities.presentation.CitySearchMachine
import actron.example.weather.feature.cities.presentation.CitySearchState
import actron.timetravel.HistoryDetails
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.window.ComposeUIViewController
import platform.UIKit.UIViewController

/** A synthetic platform test host for the real recording controls. It has no transport. */
fun RecordingPreviewFixtureViewController(): UIViewController =
    ComposeUIViewController {
        WeatherTheme { RecordingPreviewFixtureContent() }
    }

@Composable
private fun RecordingPreviewFixtureContent() {
    val viewer = remember { WeatherRecordingViewer() }
    val fixture = remember { RecordingPreviewFixture() }
    val sink = remember { FixtureRecordingSink() }
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Text("Synthetic recording preview", Modifier.testTag("ios-recording-fixture"))
        Text("Writes: ${sink.writes}", Modifier.testTag("ios-recording-fixture-writes"))
        if (sink.matches) Text("Original preview bytes", Modifier.testTag("ios-recording-fixture-matches"))
        Row {
            RecordingActions(viewer, FixtureRecordingFiles, fixture.history) { start ->
                when (val preview = viewer.sharePreview) {
                    WeatherSharePreview.Closed -> Unit
                    is WeatherSharePreview.Open -> FixtureShareAction(preview, fixture, sink, start)
                }
            }
        }
    }
}

@Composable
private fun FixtureShareAction(
    preview: WeatherSharePreview.Open,
    fixture: RecordingPreviewFixture,
    sink: FixtureRecordingSink,
    start: (WeatherShareSender) -> Unit,
) {
    var advanced by remember(preview) { mutableStateOf(false) }
    LaunchedEffect(preview) {
        advanced = fixture.advanceAfterPreview(preview.prepared.bytes())
    }
    if (advanced) {
        Text("History advanced", Modifier.testTag("ios-recording-fixture-advanced"))
        TextButton(
            onClick = {
                val expected = preview.prepared.bytes()
                start(WeatherShareSender { bytes -> sink.write(bytes, expected) })
            },
            modifier = Modifier.testTag("ios-recording-fixture-send"),
        ) { Text("Send synthetic snapshot") }
    }
}

private class FixtureRecordingSink {
    var writes by mutableStateOf(0)
        private set
    var matches by mutableStateOf(false)
        private set

    fun write(
        bytes: ByteArray,
        expected: ByteArray,
    ): WeatherShareDelivery {
        writes++
        matches = bytes.contentEquals(expected)
        return WeatherShareDelivery.Written
    }
}

private object FixtureRecordingFiles : HistoryFiles {
    override fun open(result: (HistoryFileResult) -> Unit) = result(HistoryFileResult.Cancelled)

    override fun save(
        name: String,
        bytes: ByteArray,
        result: (HistoryFileResult) -> Unit,
    ) = result(HistoryFileResult.Cancelled)
}

private class RecordingPreviewFixture {
    val history = WeatherHistory()
    private val source = history.timeline.machine("City Search", "city-search")
    private val machine = CitySearchMachine.create(LocalCitySearchRepository)

    init {
        appendSample("Original synthetic input")
    }

    fun advanceAfterPreview(expected: ByteArray): Boolean {
        appendSample("New synthetic input")
        val fresh = WeatherRecording.prepareShare(WeatherRecording.snapshot(history)).bytes()
        return !fresh.contentEquals(expected)
    }

    private fun appendSample(query: String) {
        val snapshot = machine.initialSnapshot(CitySearchState.Loading(query, 0))
        history.timeline.append(
            source,
            0,
            HistoryDetails("ChangeQuery($query)", "Action", "Handled", emptyList(), emptyList()),
            WeatherHistoryFrame(WeatherDisplay.Search(snapshot.context), snapshot.configuration.active.toSet()),
        )
    }
}
