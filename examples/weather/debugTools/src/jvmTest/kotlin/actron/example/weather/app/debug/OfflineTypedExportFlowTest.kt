@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package actron.example.weather.app.debug

import actron.core.InputAttribution
import actron.example.weather.feature.cities.presentation.CitySearchAction
import actron.example.weather.feature.cities.presentation.CitySearchEvent
import actron.example.weather.feature.cities.presentation.CitySearchState
import actron.statechart.machine.Decision
import actron.statechart.machine.DecisionObserver
import actron.statechart.machine.MachineClock
import actron.statechart.machine.MachineInput
import actron.timetravel.DecodedRecording
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TestTimeSource

/** Same real Store and selection/save controller as the supported desktop QA window. */
private suspend fun TestScope.confirmSelectedLoading(file: Path) {
    val run =
        OfflineCitySearchRun(
            backgroundScope,
            recordTyped = true,
            clock = MachineClock.monotonic(testScheduler.timeSource),
            coroutineContext = coroutineContext,
        )
    val flow = OfflineTypedExportFlow(run::prepareTypedExport)
    var writes = 0

    fun save(
        name: String,
        bytes: ByteArray,
        finish: (TypedLocalSaveResult) -> Unit,
    ) {
        assertEquals(PreparedTypedSearchExport.FILE_NAME, name)
        writes++
        Files.write(file, bytes)
        finish(TypedLocalSaveResult.Saved)
    }

    try {
        run.start()
        runCurrent()
        run.runSyntheticSearch()
        advanceTimeBy(350.milliseconds)
        runCurrent()
        assertEquals(1, run.requests.value)
        flow.preview()
        assertIs<TypedQaExportState.Preview>(flow.state.value)
        assertEquals(0, writes)
        flow.cancel()
        flow.confirm(::save)
        assertEquals(0, writes)

        flow.preview()
        flow.confirm { _, _, finish -> finish(TypedLocalSaveResult.Cancelled) }
        assertEquals(TypedQaExportState.Finished(TypedLocalSaveResult.Cancelled), flow.state.value)
        assertEquals(0, writes)

        flow.preview()
        val selected = assertIs<TypedQaExportState.Preview>(flow.state.value).prepared
        assertEquals("Loading", selected.phase)
        val expected = selected.bytes()
        // A caller cannot mutate frozen preview data by retaining its returned byte array.
        selected.bytes().fill(0)
        run.finishSyntheticSearch()
        runCurrent()
        assertEquals("Success", run.prepareTypedExport().phase)
        assertEquals(0, writes)

        flow.confirm(::save)
        flow.confirm(::save)
        assertEquals(1, writes)
        assertEquals(TypedQaExportState.Finished(TypedLocalSaveResult.Saved), flow.state.value)
        val saved: ByteArray = Files.readAllBytes(file)
        assertContentEquals(expected, saved)
        val typed =
            assertIs<DecodedRecording.Decoded<CitySearchState, CitySearchAction, Unit, CitySearchEvent>>(
                citySearchTypedCodec.decode(saved.decodeToString()),
            ).recording
        assertEquals("Loading", typed.snapshotAt(typed.length).context.typedQaPhase())
        assertEquals(selected.steps, typed.length)
        val report = WeatherDeveloperReplayHost.inspect(arrayOf(file.toString())).toString()
        assertTrue(report.contains("city-search") && report.contains("matched"))
        assertTrue(report.contains("Loading"))
        assertFalse(report.contains("Success"))
        assertFalse(report.contains("Synthetic city"))
        assertFalse(report.contains("regression"))

        flow.preview()
        flow.close()
        flow.confirm(::save)
        assertEquals(1, writes)
    } finally {
        flow.close()
        run.close()
    }
    assertFailsWith<IllegalArgumentException> { run.prepareTypedExport() }
}

class OfflineTypedExportFlowTest {
    @Test
    fun replayDistinguishesARealEarlyTimerFromAnAlignedVirtualClockEvenWhenBothShowLoading() =
        runTest {
            // A virtual scheduler can wake a timer without advancing another monotonic source.
            // This models the accelerated UI scheduler without depending on wall-clock timing.
            for (aligned in listOf(false, true)) {
                val source = if (aligned) testScheduler.timeSource else TestTimeSource()
                val run = OfflineCitySearchRun(backgroundScope, true, MachineClock.monotonic(source), coroutineContext)
                val file: Path = Files.createTempFile("actron-qa-clock-", ".json")
                try {
                    run.start()
                    runCurrent()
                    run.runSyntheticSearch()
                    advanceTimeBy(350.milliseconds)
                    runCurrent()
                    assertEquals(1, run.requests.value)
                    val preview = run.prepareTypedExport()
                    assertEquals("Loading", preview.phase)
                    Files.write(file, preview.bytes())
                    val report = WeatherDeveloperReplayHost.inspect(arrayOf(file.toString()))
                    val check =
                        report
                            .getValue("checks")
                            .jsonArray
                            .single()
                            .jsonObject
                    if (aligned) {
                        assertEquals("matched", check.getValue("status").jsonPrimitive.content)
                        assertEquals("3", check.getValue("count").jsonPrimitive.content)
                    } else {
                        assertEquals("diverged", check.getValue("status").jsonPrimitive.content)
                        assertEquals("2", check.getValue("position").jsonPrimitive.content)
                        assertEquals("true", check.getValue("identical_projection").jsonPrimitive.content)
                        assertEquals(listOf("timer_deadline"), check.getValue("categories").jsonArray.map { it.jsonPrimitive.content })
                    }
                } finally {
                    run.close()
                    Files.deleteIfExists(file)
                }
            }
        }

    @Test
    fun actualDeveloperStoreKeepsLiveTimerAndClockTogetherUnderVirtualUiOwner() =
        runTest {
            // Freeze an earlier observer before the typed recorder receives Loading. The command
            // can already be running, so waiting on requests alone is deliberately insufficient.
            val committed = CompletableDeferred<Unit>()
            val release = CountDownLatch(1)
            val beforeRecorder =
                object : DecisionObserver<CitySearchState, CitySearchAction, Unit, CitySearchEvent> {
                    override fun onCommitted(
                        input: InputAttribution,
                        machineInput: MachineInput<CitySearchAction>,
                        decision: Decision<CitySearchState, Unit, CitySearchEvent>,
                    ) {
                        if (decision.snapshot.context is CitySearchState.Loading) {
                            committed.complete(Unit)
                            check(release.await(10, TimeUnit.SECONDS)) { "Test did not release the observer" }
                        }
                    }
                }
            val session = liveOfflineCitySearchRun(backgroundScope, recordTyped = true, observers = listOf(beforeRecorder))
            val file: Path = Files.createTempFile("actron-qa-live-clock-", ".json")
            try {
                session.start()
                session.runSyntheticSearch()
                // The caller can advance virtual time independently; the live demo waits for its
                // actual repository request and never substitutes this clock for its own timer.
                advanceTimeBy(1_000.milliseconds)
                withContext(Dispatchers.Default) {
                    withTimeout(5_000) {
                        committed.await()
                        session.requests.first { it == 1 }
                    }
                }
                assertFalse(session.typedPreviewReady.value)
                assertEquals("Debouncing", session.prepareTypedExport().phase)
                release.countDown()
                withContext(Dispatchers.Default) { withTimeout(5_000) { session.typedPreviewReady.first { it } } }
                val selected = session.prepareTypedExport()
                assertEquals("Loading", selected.phase)
                Files.write(file, selected.bytes())
                val check =
                    WeatherDeveloperReplayHost
                        .inspect(arrayOf(file.toString()))
                        .getValue("checks")
                        .jsonArray
                        .single()
                        .jsonObject
                assertEquals("matched", check.getValue("status").jsonPrimitive.content)
                assertEquals("3", check.getValue("count").jsonPrimitive.content)
            } finally {
                release.countDown()
                session.close()
                Files.deleteIfExists(file)
            }
        }

    @Test
    fun explicitLocalSelectionFreezesRealStoreBytesAcrossLaterActivityAndCancelNeverWrites() =
        runTest {
            val file: Path = Files.createTempFile("actron-qa-selection-", ".json")
            try {
                confirmSelectedLoading(file)
            } finally {
                Files.deleteIfExists(file)
            }
        }

    @Test
    fun observationOnlyModeCannotPrepareTypedRecordingAndCloseDiscardsPendingSelection() =
        runTest {
            val ordinary =
                OfflineCitySearchRun(
                    backgroundScope,
                    clock = MachineClock.monotonic(testScheduler.timeSource),
                    coroutineContext = coroutineContext,
                )
            val flow = OfflineTypedExportFlow(ordinary::prepareTypedExport)
            try {
                ordinary.start()
                runCurrent()
                assertFailsWith<IllegalArgumentException> { ordinary.prepareTypedExport() }
                flow.preview()
                assertEquals(TypedQaExportState.Finished(TypedLocalSaveResult.Failed), flow.state.value)
                flow.confirm { _, _, _ -> error("Ordinary viewer must not write a typed file") }
                flow.close()
                flow.preview()
                assertEquals(TypedQaExportState.Closed, flow.state.value)
            } finally {
                flow.close()
                ordinary.close()
            }
        }
}

/** Headless acceptance uses exactly the desktop tester's owner actions and selected save callback. */
object OfflineTypedExportAcceptance {
    @JvmStatic
    fun main(args: Array<String>) {
        val chosenLocalFile: Path = Path.of(args.single())
        runTest { confirmSelectedLoading(chosenLocalFile) }
    }
}
