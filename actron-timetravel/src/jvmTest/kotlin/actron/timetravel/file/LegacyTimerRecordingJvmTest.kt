package actron.timetravel.file

import actron.observability.file.InMemorySegmentStorage
import actron.statechart.machine.MachineInput
import actron.statechart.machine.MachineTime
import actron.timetravel.ReplaySession
import actron.timetravel.ReplayStep
import actron.timetravel.ReplayVerification
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class LegacyTimerRecordingJvmTest {
    @Test
    fun publishedBeta4RecordingResumesFromRotatedTimerCheckpoint() {
        val model = LegacyTimerModel
        val resource = "/actron/timetravel/legacy/beta4-pending-timer.recording"
        val bytes = checkNotNull(javaClass.getResourceAsStream(resource)).use { it.readBytes() }
        val storage = InMemorySegmentStorage()
        storage.append(model.name).use { it.write(bytes) }

        val file =
            assertIs<RecordingFileContents.Readable<LegacyTimerModel.State, LegacyTimerModel.Input, LegacyTimerModel.NoCommand, LegacyTimerModel.Output>>(
                RecordingFiles(storage).read(model.store, model.codec),
            )
        assertEquals(1, file.firstStep)
        assertEquals(listOf(RecordingFileMark.MissingSegments(model.store, 0, 0)), file.marks)
        val start = file.recording.start
        assertEquals(LegacyTimerModel.State.Waiting, start.snapshot.context)
        val (id, timer) =
            start.snapshot.timers.entries
                .single()
        assertEquals(MachineTime(model.delay), timer.deadline)
        assertTrue(start.remaining(id) { assertEquals(model.delay, it) })
        assertEquals(
            MachineInput.TimerFired(id, timer.deadline),
            file.recording.steps
                .single()
                .input,
        )

        val replay = ReplaySession(model.machine, file.recording)
        assertEquals(ReplayVerification.Passed, replay.verification())
        val step = assertIs<ReplayStep.Matched<LegacyTimerModel.State, LegacyTimerModel.Input, LegacyTimerModel.NoCommand, LegacyTimerModel.Output>>(replay.stepForward())
        assertEquals(LegacyTimerModel.State.Completed, step.decision.snapshot.context)
        assertTrue(
            step.decision.snapshot.timers
                .isEmpty(),
        )
        assertEquals(listOf(id), step.decision.timersCancelled)
    }
}
