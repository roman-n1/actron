package actron.example.weather

import actron.example.weather.core.domain.City
import actron.example.weather.feature.cities.domain.CityOption
import actron.example.weather.feature.cities.presentation.CitySearchAction
import actron.example.weather.feature.cities.presentation.CitySearchEvent
import actron.example.weather.feature.cities.presentation.CitySearchMachine
import actron.example.weather.feature.cities.presentation.CitySearchState
import actron.statechart.ActionMatcher
import actron.statechart.AtomicState
import actron.statechart.EffectKey
import actron.statechart.GuardKey
import actron.statechart.StateChartDefinition
import actron.statechart.StateId
import actron.statechart.Transition
import actron.statechart.Trigger
import actron.statechart.machine.DecisionOutcome
import actron.statechart.machine.DefinitionId
import actron.statechart.machine.DefinitionVersion
import actron.statechart.machine.ExecutorCheckpoint
import actron.statechart.machine.Machine
import actron.statechart.machine.MachineInput
import actron.statechart.machine.MachineTime
import actron.statechart.test.SequenceFailure
import actron.statechart.test.replaySequence
import actron.statechart.test.shrink
import actron.timetravel.DecodedRecording
import actron.timetravel.RecordingCodec
import actron.timetravel.ReplaySession
import actron.timetravel.ReplayVerification
import actron.timetravel.recordInputs
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.serializer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

class RecordedCitySearchRegressionTest {
    @Test
    fun selectedExecutableRecordingProducesTheSameRegressionBeforeAndAfterShrinking() {
        val broken = lateResultFixture(acceptsStale = true)
        val fixed = lateResultFixture(acceptsStale = false)
        val initial = broken.initialSnapshot(SearchProbe())
        val inputs = recordLateSearch(broken, SearchProbe())
        val text = recordedSearchCodec.encode(broken.recordInputs(initial, inputs))
        val selected = selectedInputs(text, broken, endExclusive = inputs.lastIndex)
        val reduced =
            broken.shrink(initial, selected, maxAttempts = 100) { original, candidate ->
                original.identities == candidate.identities && candidate.isLateLondonResult()
            }

        assertFalse(reduced.truncated)
        assertTrue(reduced.failure.inputs.size < selected.size)
        assertTrue(reduced.failure.isLateLondonResult())
        assertFailsWith<AssertionError> { assertNoRegression(broken, reduced.failure.inputs) }
        assertNoRegression(fixed, reduced.failure.inputs)
        // The fixed definition may diverge from the bad trace. The regression asserts the rule instead.
        val fixedRun = fixed.recordInputs(fixed.initialSnapshot(SearchProbe()), selected + inputs.last())
        assertEquals(
            paris,
            fixedRun
                .snapshotAt(fixedRun.length)
                .context.results
                .single(),
        )
    }

    @Test
    fun currentWeatherSearchIgnoresTheOldAnswerButAcceptsTheCurrentOne() {
        val actual = CitySearchMachine.create { error("Offline replay must not call the repository") }
        val inputs = recordLateSearch(actual, CitySearchState.Idle())
        val run = actual.recordInputs(actual.initialSnapshot(CitySearchState.Idle()), inputs)
        assertEquals(CitySearchState.Loading("London", 1), run.snapshotAt(3).context)
        val loading = run.snapshotAt(run.length - 2)
        assertEquals(CitySearchState.Loading("Paris", 2), loading.context)
        assertEquals(loading, run.snapshotAt(run.length - 1))
        assertEquals(CitySearchState.Success("Paris", 2, listOf(paris)), run.snapshotAt(run.length).context)
    }

    @Test
    fun displayOnlyOrWrongDefinitionCannotBeUsedAsExecutableSource() {
        val broken = lateResultFixture(acceptsStale = true)
        val display =
            actron.example.weather.app.debug.WeatherRecording
                .export(recordingHistory())
                .decodeToString()
        val invalid = assertFailsWith<IllegalArgumentException> { selectedInputs(display, broken, endExclusive = 1) }
        assertTrue(invalid.message.orEmpty().contains("executable recording"))
        val run = broken.recordInputs(broken.initialSnapshot(SearchProbe()), recordLateSearch(broken, SearchProbe()))
        val wrongVersion = lateResultFixture(acceptsStale = true, version = DefinitionVersion("2"))
        val mismatch = assertFailsWith<IllegalArgumentException> { selectedInputs(recordedSearchCodec.encode(run), wrongVersion, endExclusive = 1) }
        assertTrue(mismatch.message.orEmpty().contains("version"))
    }
}

private fun assertNoRegression(
    machine: Machine<SearchProbe, CitySearchAction, Unit, CitySearchEvent>,
    inputs: List<MachineInput<CitySearchAction>>,
) {
    assertFalse(
        machine.replaySequence(machine.initialSnapshot(SearchProbe()), inputs) { failure ->
            assertTrue(failure.isLateLondonResult())
        },
        "An old London answer must not replace the active Paris search",
    )
}

private fun SequenceFailure<SearchProbe, CitySearchAction>.isLateLondonResult(): Boolean =
    identities == setOf("invariant:stale-search-result:false") &&
        snapshot.context.started == listOf("London", "Paris") &&
        snapshot.context.revision == 2L &&
        snapshot.context.results == listOf(london) &&
        inputs.last() is MachineInput.Dispatch &&
        (inputs.last() as MachineInput.Dispatch).action == CitySearchAction.Found(1, listOf(london))

private fun selectedInputs(
    text: String,
    machine: Machine<SearchProbe, CitySearchAction, Unit, CitySearchEvent>,
    endExclusive: Int,
): List<MachineInput<CitySearchAction>> {
    val recording =
        when (val decoded = recordedSearchCodec.decode(text)) {
            is DecodedRecording.Decoded -> decoded.recording
            is DecodedRecording.Invalid -> throw IllegalArgumentException("Expected an executable recording, not a display-only import: ${decoded.reason}")
            is DecodedRecording.Unsupported -> throw IllegalArgumentException("Unsupported executable recording: ${decoded.reason}")
        }
    require(recording.definition == machine.id && recording.version == machine.version) {
        "Executable recording has a different machine definition or version"
    }
    val initial: ExecutorCheckpoint<SearchProbe, Unit> = ExecutorCheckpoint.initial(machine.initialSnapshot(SearchProbe()))
    require(recording.start == initial) {
        "This regression requires the fixture's original start checkpoint"
    }
    require(endExclusive in 1..recording.length) { "Invalid selected end position" }
    require(ReplaySession(machine, recording).verification(to = endExclusive) == ReplayVerification.Passed) {
        "Selected executable recording does not reproduce on the original definition"
    }
    return recording.steps.take(endExclusive).map { it.input }
}

@Serializable
internal data class SearchProbe(
    val query: String = "",
    val revision: Long = 0,
    val started: List<String> = emptyList(),
    val resultRevision: Long = 0,
    val results: List<CityOption> = emptyList(),
)

internal val recordedSearchCodec =
    RecordingCodec(SearchProbe.serializer(), CitySearchAction.serializer(), Unit.serializer(), CitySearchEvent.serializer())
private val london = CityOption(City("London", 51.5, -0.12))
private val paris = CityOption(City("Paris", 48.85, 2.35))

// Fixture-only mutant; neither production search nor its recording definition is modified.
internal fun lateResultFixture(
    acceptsStale: Boolean,
    version: DefinitionVersion = DefinitionVersion("1"),
): Machine<SearchProbe, CitySearchAction, Unit, CitySearchEvent> {
    val idle = StateId("Idle")
    val waiting = StateId("Debouncing")
    val loading = StateId("Loading")
    val done = StateId("Success")
    val change = ActionMatcher.of<CitySearchAction.ChangeQuery>("ChangeQuery")
    val result = ActionMatcher.of<CitySearchAction.Found>("Found")
    val changeQuery = EffectKey("change-query")
    val acceptResult = EffectKey("accept-result")
    val matches = GuardKey("same-revision")
    val graph =
        StateChartDefinition(
            idle,
            listOf(idle, waiting, loading, done).map { AtomicState(it) },
            listOf(
                Transition(idle, waiting, change, effect = changeQuery),
                Transition(loading, waiting, change, effect = changeQuery),
                Transition(waiting, loading, Trigger.After(350.milliseconds)),
                Transition(loading, done, result, guard = matches, effect = acceptResult),
            ),
        )
    return Machine(DefinitionId("weather-late-result-fixture"), version, graph) {
        effect(changeQuery) { context, action ->
            context.copy(query = (action as CitySearchAction.ChangeQuery).query, revision = context.revision + 1)
        }
        onEnter(loading) { context = context.copy(started = context.started + context.query) }
        guard(matches) { snapshot, action -> acceptsStale || (action as CitySearchAction.Found).revision == snapshot.context.revision }
        effect(acceptResult) { context, action ->
            val answer = action as CitySearchAction.Found
            context.copy(resultRevision = answer.revision, results = answer.results)
        }
        invariant("stale-search-result") { state ->
            !state.isActive(done) || state.context.resultRevision == state.context.revision
        }
    }
}

internal fun <C : Any> recordLateSearch(
    machine: Machine<C, CitySearchAction, Unit, CitySearchEvent>,
    context: C,
): List<MachineInput<CitySearchAction>> {
    var snapshot = machine.initialSnapshot(context)
    val inputs = mutableListOf<MachineInput<CitySearchAction>>()

    fun append(input: MachineInput<CitySearchAction>) {
        val decision = machine.decide(snapshot, input)
        check(decision.outcome !is DecisionOutcome.Failed)
        snapshot = decision.snapshot
        inputs += input
    }

    fun timer() {
        val (id, info) = snapshot.timers.entries.single()
        append(MachineInput.TimerFired(id, info.deadline))
    }

    fun dispatch(
        action: CitySearchAction,
        at: Int,
    ) = append(MachineInput.Dispatch(action, MachineTime(at.milliseconds)))

    append(MachineInput.Start(MachineTime.Zero))
    dispatch(CitySearchAction.ChangeQuery("London"), 0)
    timer()
    dispatch(CitySearchAction.ChangeQuery("Paris"), 351)
    timer()
    dispatch(CitySearchAction.Retry, 701) // Unrelated noise for the shrinker to remove.
    dispatch(CitySearchAction.Found(1, listOf(london)), 702)
    dispatch(CitySearchAction.Found(2, listOf(paris)), 703)
    return inputs
}

internal fun lateLondonResult(failure: SequenceFailure<SearchProbe, CitySearchAction>): Boolean = failure.isLateLondonResult()
