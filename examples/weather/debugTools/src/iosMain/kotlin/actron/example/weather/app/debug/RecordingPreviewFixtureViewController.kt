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
        val viewer = remember { WeatherRecordingViewer() }
        val fixture = remember { RecordingPreviewFixture() }
        var writes by remember { mutableStateOf(0) }
        var matches by remember { mutableStateOf(false) }
        WeatherTheme {
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                Text("Synthetic recording preview", Modifier.testTag("ios-recording-fixture"))
                Text("Writes: $writes", Modifier.testTag("ios-recording-fixture-writes"))
                if (matches) Text("Original preview bytes", Modifier.testTag("ios-recording-fixture-matches"))
                Row {
                    RecordingActions(viewer, FixtureRecordingFiles, fixture.history) { start ->
                        val preview = viewer.sharePreview
                        if (preview is WeatherSharePreview.Open) {
                            var advanced by remember(preview) { mutableStateOf(false) }
                            LaunchedEffect(preview) {
                                fixture.appendSample("New synthetic input")
                                val fresh = WeatherRecording.prepareShare(WeatherRecording.snapshot(fixture.history)).bytes()
                                advanced = !fresh.contentEquals(preview.prepared.bytes())
                            }
                            if (advanced) {
                                Text("History advanced", Modifier.testTag("ios-recording-fixture-advanced"))
                                TextButton(
                                    onClick = {
                                        val expected = preview.prepared.bytes()
                                        start(
                                            WeatherShareSender { bytes ->
                                                writes++
                                                matches = bytes.contentEquals(expected)
                                                WeatherShareDelivery.Written
                                            },
                                        )
                                    },
                                    modifier = Modifier.testTag("ios-recording-fixture-send"),
                                ) { Text("Send synthetic snapshot") }
                            }
                        }
                    }
                }
            }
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

    fun appendSample(query: String) {
        val snapshot = machine.initialSnapshot(CitySearchState.Loading(query, 0))
        history.timeline.append(
            source,
            0,
            HistoryDetails("ChangeQuery($query)", "Action", "Handled", emptyList(), emptyList()),
            WeatherHistoryFrame(WeatherDisplay.Search(snapshot.context), snapshot.configuration.active.toSet()),
        )
    }
}
