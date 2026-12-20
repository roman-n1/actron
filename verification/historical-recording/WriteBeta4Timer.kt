package actron.timetravel.file

import actron.core.InputAttribution
import actron.observability.file.InMemorySegmentStorage
import actron.statechart.machine.MachineInput
import actron.statechart.machine.MachineTime
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.nio.file.Path

// Compile and run against the published beta.4 jars only, not the current source build.
fun main(args: Array<String>) =
    runBlocking {
        val model = LegacyTimerModel
        val storage = InMemorySegmentStorage()
        val sink =
            RecordingFileSink(
                model.store,
                model.machine,
                model.initial,
                model.codec,
                storage,
                this,
                RecordingFileConfig(maxSegmentBytes = 1, maxSegments = 1),
            )
        val start = MachineInput.Start(MachineTime.Zero)
        val initial = model.machine.decide(model.machine.initialSnapshot(model.initial), start)
        sink.onCommitted(InputAttribution.Unattributed, start, initial)
        val timer = initial.timersScheduled.single()
        val fire = MachineInput.TimerFired(timer.id, timer.deadline)
        val completed = model.machine.decide(initial.snapshot, fire)
        check(completed.snapshot.context == LegacyTimerModel.State.Completed)
        sink.onCommitted(InputAttribution.Unattributed, fire, completed)
        sink.close()
        check(sink.segments == listOf(model.name) && sink.stats.written == 2L && sink.stats.dropped == 0L)
        val bytes = storage.read(model.name)
        val decoded = RecordingFileFormat.decodeSegment(model.name, bytes, model.codec)
        check(decoded is DecodedRecordingSegment.Readable && decoded.finished)
        check(decoded.header.firstStep == 1 && decoded.start.snapshot.timers.keys == setOf(timer.id))
        Files.write(Path.of(args.single()), bytes)
        Unit
    }
