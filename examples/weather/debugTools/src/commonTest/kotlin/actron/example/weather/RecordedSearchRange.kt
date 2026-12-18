package actron.example.weather

import actron.example.weather.feature.cities.presentation.CitySearchAction
import actron.example.weather.feature.cities.presentation.CitySearchEvent
import actron.statechart.machine.ExecutorCheckpoint
import actron.statechart.machine.Machine
import actron.statechart.machine.MachineInput
import actron.statechart.test.SequenceFailure
import actron.statechart.test.replaySequence
import actron.statechart.test.shrink
import actron.timetravel.DecodedRecording
import actron.timetravel.ReplaySession
import actron.timetravel.ReplayVerification
import actron.timetravel.recordInputs
import kotlin.test.assertFalse
import kotlin.time.Duration.Companion.milliseconds

internal data class RecordedSearchInputs(
    val setup: List<MachineInput<CitySearchAction>>,
    val selected: List<MachineInput<CitySearchAction>>,
)

internal data class RecordedSearchExport(
    val checkpoint: ExecutorCheckpoint<SearchProbe, Unit>,
    val inputs: RecordedSearchInputs,
    val kotlinSource: String,
)

/** Fixture-only export; the source definition and the caller's failure predicate supply the semantics. */
internal fun exportRecordedSearchRange(
    text: String,
    original: Machine<SearchProbe, CitySearchAction, Unit, CitySearchEvent>,
    from: Int,
    to: Int,
    failsAsExpected: (SequenceFailure<SearchProbe, CitySearchAction>) -> Boolean,
): RecordedSearchExport {
    require(text.length <= 262_144 && text.encodeToByteArray().size <= 262_144) { "Executable recording exceeds 256 KiB" }
    val recording =
        when (val decoded = recordedSearchCodec.decode(text)) {
            is DecodedRecording.Decoded -> decoded.recording
            is DecodedRecording.Invalid -> throw IllegalArgumentException("Expected an executable recording: ${decoded.reason}")
            is DecodedRecording.Unsupported -> throw IllegalArgumentException("Unsupported executable recording: ${decoded.reason}")
        }
    require(recording.definition == original.id && recording.version == original.version) {
        "Executable recording has a different machine definition or version"
    }
    val initial: ExecutorCheckpoint<SearchProbe, Unit> = ExecutorCheckpoint.initial(original.initialSnapshot(SearchProbe()))
    require(recording.start == initial) { "Export requires the fixture's original start checkpoint" }
    require(from >= 0 && from < to && to <= minOf(recording.length, 256)) { "Invalid selected range or more than 256 steps" }
    val replay = ReplaySession(original, recording)
    require(replay.verification(from = 0, to = to) == ReplayVerification.Passed) {
        "Selected executable recording does not reproduce on the original definition"
    }
    replay.seek(from)
    val checkpoint = replay.checkpoint
    if (checkpoint.snapshot.isStarted) {
        require(original.checkInvariants(checkpoint.snapshot).isEmpty()) {
            "Selected range starts after an invariant was already violated; choose an earlier start"
        }
    }
    val selected = recording.steps.subList(from, to).map { it.input }
    val setup = recording.steps.take(from).map { it.input }
    // Require supported inputs even if shrinking would discard them.
    (setup + selected).forEach { renderSearchInput(it) }
    val shrunk =
        original.shrink(checkpoint.snapshot, selected, maxAttempts = 100) { previous, candidate ->
            previous.identities == candidate.identities && failsAsExpected(candidate)
        }
    require(!shrunk.truncated) { "Selected range did not finish shrinking within the attempt budget" }
    val inputs = RecordedSearchInputs(setup, shrunk.failure.inputs)
    return RecordedSearchExport(checkpoint, inputs, renderKotlin(inputs))
}

/** Run the generated input skeleton against the corrected rules, not an expected broken trace. */
internal fun checkRecordedSearchRange(
    machine: Machine<SearchProbe, CitySearchAction, Unit, CitySearchEvent>,
    inputs: RecordedSearchInputs,
) {
    val setup = machine.recordInputs(machine.initialSnapshot(SearchProbe()), inputs.setup)
    val checkpoint = setup.checkpointAt(setup.length)
    val times = listOf(checkpoint.now) + inputs.selected.map { it.now }
    require(times.zipWithNext().all { (before, after) -> before <= after }) { "Selected inputs moved logical time backwards" }
    // The test checks a developer-authored invariant; the recording is not the expected result.
    var identities = emptySet<String>()
    val failed = machine.replaySequence(checkpoint.snapshot, inputs.selected) { identities = it.identities }
    assertFalse(failed, "Recorded range broke rule: $identities")
}

private fun renderKotlin(inputs: RecordedSearchInputs): String =
    renderSearchKotlinFixture(importCities = true) {
        appendLine("// Generated offline fixture: setup restores the selected checkpoint, including its timers.")
        appendLine("internal fun generatedRecordedSearchRange(): RecordedSearchInputs =")
        appendLine("    RecordedSearchInputs(")
        appendInputs("setup", inputs.setup)
        appendInputs("selected", inputs.selected)
        appendLine("    )")
    }

private fun StringBuilder.appendInputs(
    label: String,
    inputs: List<MachineInput<CitySearchAction>>,
) {
    if (inputs.isEmpty()) {
        appendLine("        $label = emptyList(),")
        return
    }
    appendLine("        $label =")
    appendSearchInputList(inputs, indent = "            ", suffix = ",")
}
