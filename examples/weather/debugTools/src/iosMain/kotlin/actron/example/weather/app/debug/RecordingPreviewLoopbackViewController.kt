package actron.example.weather.app.debug

import actron.example.weather.app.theme.WeatherTheme
import actron.statechart.machine.DefinitionId
import actron.statechart.machine.DefinitionVersion
import actron.statechart.machine.StateId
import actron.statechart.machine.TransitionCoverage
import actron.statechart.machine.TransitionId
import actron.timetravel.HistoryMachine
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.window.ComposeUIViewController
import platform.UIKit.UIViewController

/** Native CI uses only a preseeded synthetic recording; this host still requires a real tap. */
fun RecordingPreviewLoopbackViewController(
    recording: String,
    pairingCode: String,
    writer: IosSimulatorRecordingShare,
): UIViewController =
    ComposeUIViewController {
        val fixture = remember(recording, writer) { LoopbackPreviewFixture(recording, writer) }
        CompositionLocalProvider(LocalWeatherShareChannel provides WeatherShareChannel.Simulator) {
            WeatherTheme { LoopbackFixtureContent(fixture, pairingCode) }
        }
    }

@Composable
private fun LoopbackFixtureContent(
    fixture: LoopbackPreviewFixture,
    pairingCode: String,
) {
    val viewer = remember { WeatherRecordingViewer() }
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Text("Synthetic Simulator handoff")
        Text("Transfers attempted: ${fixture.writer.attempts}")
        if (fixture.writer.matches) Text("Original Retry bytes")
        Row {
            RecordingActions(viewer, NoFixtureFiles, fixture.history) { start ->
                when (val preview = viewer.sharePreview) {
                    WeatherSharePreview.Closed -> Unit
                    is WeatherSharePreview.Open -> LoopbackFixtureAction(preview, fixture, pairingCode, start)
                }
            }
        }
    }
}

@Composable
private fun LoopbackFixtureAction(
    preview: WeatherSharePreview.Open,
    fixture: LoopbackPreviewFixture,
    pairingCode: String,
    start: (WeatherShareSender) -> Unit,
) {
    var advanced by remember(preview) { mutableStateOf(false) }
    LaunchedEffect(preview) {
        advanced = fixture.previewOpened()
    }
    if (advanced) Text("Retry history advanced")
    SimulatorRecordingShareAction(fixture.writer, pairingCode, start)
}

private object NoFixtureFiles : HistoryFiles {
    override fun open(result: (HistoryFileResult) -> Unit) = result(HistoryFileResult.Cancelled)

    override fun save(
        name: String,
        bytes: ByteArray,
        result: (HistoryFileResult) -> Unit,
    ) = result(HistoryFileResult.Cancelled)
}

private class LoopbackPreviewFixture(
    recording: String,
    delegate: IosSimulatorRecordingShare,
) {
    val history = WeatherHistory()
    private val original = recording.encodeToByteArray()
    val writer = CountingLoopbackWriter(delegate, original)
    private var opened = 0

    init {
        val source = WeatherRecording.import(original)
        check(source.entries.size in 1 until history.capacity)
        val machines = mutableMapOf<Long, HistoryMachine>()
        val versions = source.definitions.associate { DefinitionId(it.id) to DefinitionVersion(it.version) }
        for (entry in source.entries) {
            val stable = entry.machine.stableId
            val machine = machines.getOrPut(entry.machine.id) { history.timeline.machine(stable, stable) }
            val definition = DefinitionId(stable)
            val hits = entry.snapshot.hits.mapKeys { TransitionId(it.key) }
            val coverage = TransitionCoverage(definition, versions.getValue(definition), hits)
            val frame =
                WeatherHistoryFrame(
                    entry.snapshot.screen,
                    entry.snapshot.active
                        .map(::StateId)
                        .toSet(),
                    mapOf(definition to coverage),
                )
            history.timeline.append(machine, entry.branch, entry.details, frame)
        }
        check(frozenBytes().contentEquals(original)) { "Synthetic Retry fixture did not round-trip" }
    }

    /** The first open is cancelled before mutating; only the second open advances the timeline. */
    fun previewOpened(): Boolean {
        opened++
        if (opened != 2) return false
        val last =
            history.timeline.entries.value
                .last()
        history.timeline.append(last.machine, last.branch, last.details, last.snapshot)
        return !frozenBytes().contentEquals(original)
    }

    private fun frozenBytes(): ByteArray = WeatherRecording.prepareShare(WeatherRecording.snapshot(history)).bytes()
}

private class CountingLoopbackWriter(
    private val delegate: IosSimulatorRecordingShare,
    private val expected: ByteArray,
) : IosSimulatorRecordingShare {
    var attempts by mutableStateOf(0)
        private set
    var matches by mutableStateOf(false)
        private set

    override fun write(
        pairingCode: String,
        frozenRecording: ByteArray,
        written: () -> Unit,
        unavailable: () -> Unit,
    ): () -> Unit {
        attempts++
        matches = frozenRecording.contentEquals(expected)
        return delegate.write(pairingCode, frozenRecording, written, unavailable)
    }
}
