package actron.example.weather

import actron.example.weather.app.debug.WeatherRecording
import actron.statechart.machine.DefinitionVersion
import actron.statechart.machine.MachineInput
import actron.timetravel.recordInputs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

class RecordedSearchRangeTest {
    @Test
    fun reducedRangeStartsWithTheRealArmedTimer() {
        val broken = lateResultFixture(acceptsStale = true)
        val example = recordedLateSearchExample()
        val exported = exportRecordedSearchRange(example, broken, 4, 7, ::lateLondonResult)
        val (timer, reply) = exported.inputs.selected
        val armed = assertEqualsAndGetTimer(exported, timer)
        assertEquals(701.milliseconds, armed.now.sinceStart)
        assertEquals(702.milliseconds, reply.now.sinceStart)
        assertEquals(exported.inputs, generatedRecordedSearchRange())
        val failed = assertFailsWith<AssertionError> { checkRecordedSearchRange(broken, generatedRecordedSearchRange()) }
        assertTrue(failed.message.orEmpty().contains("stale-search-result"))
        checkRecordedSearchRange(lateResultFixture(acceptsStale = false), generatedRecordedSearchRange())
    }

    private fun assertEqualsAndGetTimer(
        exported: RecordedSearchExport,
        timer: MachineInput<*>,
    ): MachineInput.TimerFired {
        val firing = kotlin.test.assertIs<MachineInput.TimerFired>(timer)
        assertEquals(4, exported.inputs.setup.size)
        assertEquals(2, exported.inputs.selected.size)
        assertEquals(351.milliseconds, exported.checkpoint.now.sinceStart)
        assertEquals(
            firing.now,
            exported.checkpoint.snapshot.timers
                .getValue(firing.timer)
                .deadline,
        )
        return firing
    }

    @Test
    fun rejectsACutAlreadyInsideTheBrokenState() {
        val broken = lateResultFixture(acceptsStale = true)
        val example = recordedLateSearchExample()
        val rejected =
            assertFailsWith<IllegalArgumentException> {
                exportRecordedSearchRange(example, broken, 7, 8, ::lateLondonResult)
            }
        assertTrue(rejected.message.orEmpty().contains("starts after an invariant was already violated"))
    }

    @Test
    fun rejectsInvalidRangeWrongVersionAndUnreproducibleSource() {
        val broken = lateResultFixture(acceptsStale = true)
        val example = recordedLateSearchExample()
        assertTrue(
            assertFailsWith<IllegalArgumentException> { exportRecordedSearchRange(example, broken, 4, 4, ::lateLondonResult) }
                .message
                .orEmpty()
                .contains("range"),
        )
        val incompatible = lateResultFixture(acceptsStale = true, version = DefinitionVersion("2"))
        assertTrue(
            assertFailsWith<IllegalArgumentException> {
                exportRecordedSearchRange(example, incompatible, 4, 7, ::lateLondonResult)
            }.message.orEmpty().contains("version"),
        )
        val corrected = lateResultFixture(acceptsStale = false)
        assertTrue(
            assertFailsWith<IllegalArgumentException> {
                exportRecordedSearchRange(example, corrected, 4, 7, ::lateLondonResult)
            }.message.orEmpty().contains("does not reproduce"),
        )
        val display = WeatherRecording.export(recordingHistory()).decodeToString()
        val rejected = assertFailsWith<IllegalArgumentException> { exportRecordedSearchRange(display, broken, 4, 7, ::lateLondonResult) }
        assertTrue(rejected.message.orEmpty().contains("executable recording"))
        assertFailsWith<IllegalArgumentException> { exportRecordedSearchRange(example, broken, 4, 7) { false } }
    }
}

internal fun recordedLateSearchExample(): String {
    val broken = lateResultFixture(acceptsStale = true)
    return recordedSearchCodec.encode(broken.recordInputs(broken.initialSnapshot(SearchProbe()), recordLateSearch(broken, SearchProbe())))
}
