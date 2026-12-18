package actron.example.weather

import actron.example.weather.feature.cities.domain.CityOption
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
    (setup + selected).forEach { renderInput(it) }
    val shrunk =
        original.shrink(checkpoint.snapshot, selected, maxAttempts = 100) { previous, candidate ->
            previous.identities == candidate.identities && failsAsExpected(candidate)
        }
    require(!shrunk.truncated) { "Selected range did not finish shrinking within the attempt budget" }
    val inputs = RecordedSearchInputs(setup, shrunk.failure.inputs)
    val kotlinSource = renderKotlin(inputs)
    require(kotlinSource.length <= 32_768) { "Generated Kotlin fixture exceeds 32 KiB" }
    return RecordedSearchExport(checkpoint, inputs, kotlinSource)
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
    buildString {
        appendLine("package actron.example.weather")
        appendLine()
        appendLine("import actron.example.weather.core.domain.City")
        appendLine("import actron.example.weather.feature.cities.domain.CityOption")
        appendLine("import actron.example.weather.feature.cities.presentation.CitySearchAction")
        appendLine("import actron.statechart.machine.MachineInput")
        appendLine("import actron.statechart.machine.MachineTime")
        appendLine("import actron.statechart.machine.TimerId")
        appendLine("import kotlin.time.Duration.Companion.milliseconds")
        appendLine()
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
    appendLine("            listOf(")
    for (input in inputs) appendLine("                ${renderInput(input)},")
    appendLine("            ),")
}

private fun renderInput(input: MachineInput<CitySearchAction>): String {
    val time = input.now.sinceStart
    require(time.isFinite() && time >= 0.milliseconds && time == time.inWholeMilliseconds.milliseconds) {
        "Only nonnegative whole-millisecond timestamps can be exported"
    }
    val at = "MachineTime(${time.inWholeMilliseconds}.milliseconds)"
    return when (input) {
        is MachineInput.Start -> "MachineInput.Start($at)"
        is MachineInput.TimerFired -> "MachineInput.TimerFired(TimerId(${input.timer.value}L), $at)"
        is MachineInput.Dispatch -> "MachineInput.Dispatch(${renderAction(input.action)}, $at)"
        else -> throw IllegalArgumentException("This Kotlin fixture only supports start, timer, and typed search actions")
    }
}

private fun renderAction(action: CitySearchAction): String =
    when (action) {
        is CitySearchAction.ChangeQuery -> {
            "CitySearchAction.ChangeQuery(${kotlinLiteral(action.query)})"
        }

        CitySearchAction.Retry -> {
            "CitySearchAction.Retry"
        }

        is CitySearchAction.Found -> {
            val options = action.results.joinToString(", ", transform = ::renderCity)
            "CitySearchAction.Found(${action.revision}L, listOf($options))"
        }

        else -> {
            throw IllegalArgumentException("This Kotlin fixture only supports ChangeQuery, Retry, and Found")
        }
    }

private fun renderCity(option: CityOption): String {
    val city = option.city
    require(city.latitude.isFinite() && city.longitude.isFinite()) { "City coordinates must be finite" }
    val base = "City(${kotlinLiteral(city.name)}, ${city.latitude}, ${city.longitude})"
    return if (option.region.isEmpty()) "CityOption($base)" else "CityOption($base, ${kotlinLiteral(option.region)})"
}

private fun kotlinLiteral(text: String): String =
    buildString {
        append('"')
        for (char in text) {
            when {
                char == '"' || char == '\\' || char == '$' -> append('\\').append(char)
                char in ' '..'~' -> append(char)
                else -> append("\\u").append(char.code.toString(16).padStart(4, '0'))
            }
        }
        append('"')
    }
