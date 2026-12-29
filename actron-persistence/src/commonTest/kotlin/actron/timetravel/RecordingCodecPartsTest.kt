package actron.timetravel

import actron.core.Action
import actron.core.Event
import actron.observability.FailureDescriptor
import actron.statechart.StateId
import actron.statechart.machine.ActivationId
import actron.statechart.machine.DefinitionId
import actron.statechart.machine.DefinitionVersion
import actron.statechart.machine.EntryOutput
import actron.statechart.machine.ExecutorCheckpoint
import actron.statechart.machine.IgnoreReason
import actron.statechart.machine.MachineInput
import actron.statechart.machine.MachineTime
import actron.statechart.machine.typedStateMachine
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonTransformingSerializer
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RecordingCodecPartsTest {
    @Serializable private data object Tick : Action

    @Serializable private data object Empty : Event

    private val codec = RecordingCodec(Int.serializer(), Tick.serializer(), String.serializer(), Empty.serializer())
    private val definition = DefinitionId("parts")
    private val version = DefinitionVersion("1")

    @Test
    fun everyEntryOutcomeRoundTripsThroughTheStepCodec() {
        val outputs: List<EntryOutput<Tick>> = listOf(EntryOutput.Completed, EntryOutput.Dispatch(Tick), EntryOutput.Transition(context = 7, expectedContext = 3), EntryOutput.Emit(Empty))
        outputs.forEach { output ->
            val step = RecordedStep.Ignored<Int, Tick, String, Empty>(MachineInput.EntryResult(ActivationId(1), output, MachineTime.Zero), IgnoreReason.StaleCommand)
            assertEquals(step, codec.decodeStep(codec.encodeStep(step), definition, version))
        }
    }

    @Test
    fun entryTransitionAcceptsAnOpaqueJsonNullContextButRejectsAMissingPayload() {
        val serializer =
            object : JsonTransformingSerializer<Int>(Int.serializer()) {
                override fun transformSerialize(element: JsonElement): JsonElement = JsonNull

                override fun transformDeserialize(element: JsonElement): JsonElement {
                    assertEquals(JsonNull, element)
                    return JsonPrimitive(7)
                }
            }
        val opaque = RecordingCodec(serializer, Tick.serializer(), String.serializer(), Empty.serializer())
        val step = RecordedStep.Ignored<Int, Tick, String, Empty>(MachineInput.EntryResult(ActivationId(1), EntryOutput.Transition(context = 7, expectedContext = 7), MachineTime.Zero), IgnoreReason.StaleCommand)
        val saved = opaque.encodeStep(step)
        assertTrue(saved.contains("\"entryContext\":null"))
        assertTrue(saved.contains("\"entryExpectedContext\":null"))
        assertFailsWith<IllegalArgumentException> { opaque.decodeStep(saved.replace(",\"entryExpectedContext\":null", ""), definition, version) }
        assertEquals(step, opaque.decodeStep(saved, definition, version))
        assertFailsWith<IllegalArgumentException> { opaque.decodeStep(saved.replace(",\"entryContext\":null", ""), definition, version) }
    }

    @Test
    fun checkpointDurationFailureKeepsItsPublicMessageAndLocation() {
        val idle = StateId("Idle")
        val machine = typedStateMachine<Int, Tick, String, Empty>(definition, version, idle) { state(idle) {} }
        val checkpoint = ExecutorCheckpoint<Int, String>(machine.initialSnapshot(0), MachineTime.Zero)
        val saved = codec.encodeCheckpoint(checkpoint)
        assertEquals(checkpoint, codec.decodeCheckpoint(saved, definition, version))
        val corrupted = saved.replace("\"now\":\"PT0S\"", "\"now\":\"invalid\"")
        assertTrue(corrupted != saved)

        val error = assertFailsWith<IllegalArgumentException> { codec.decodeCheckpoint(corrupted, definition, version) }

        assertEquals("not an ISO-8601 duration: 'invalid' (at checkpoint)", error.message)
        assertNull(error.cause)
    }

    @Test
    fun aMissingStepActionKeepsItsPublicMessageAndLocation() {
        val saved = """{"input":{"type":"dispatch","now":"PT0S"},"ignored":"NoTransition"}"""

        val error = assertFailsWith<IllegalArgumentException> { codec.decodeStep(saved, definition, version) }

        assertEquals("missing action (at step: action)", error.message)
        assertNull(error.cause)
    }

    @Test
    fun multipleStepOutcomesAreInvalidRatherThanSilentlySelectingOne() {
        val idle = StateId("Idle")
        val machine = typedStateMachine<Int, Tick, String, Empty>(definition, version, idle) { state(idle) {} }
        val initial = machine.initialSnapshot(0)
        val input = MachineInput.Start(MachineTime.Zero)
        val committed = RecordedStep.Committed<Int, Tick, String, Empty>(input, machine.decide(initial, input))
        val ignored = RecordedStep.Ignored<Int, Tick, String, Empty>(input, IgnoreReason.NoTransition)
        val failed = RecordedStep.Failed<Int, Tick, String, Empty>(input, FailureDescriptor.of(IllegalStateException("synthetic failure")))
        val outcomes = listOf(committed, ignored, failed)
        val wire =
            outcomes.map { step ->
                val saved = codec.encodeStep(step)
                assertEquals(step, codec.decodeStep(saved, definition, version))
                Json.parseToJsonElement(saved).jsonObject
            }
        val document = Json.parseToJsonElement(codec.encode(Recording(definition, version, initial, listOf(committed)))).jsonObject
        val combinations = listOf(listOf(0, 1), listOf(0, 2), listOf(1, 2), listOf(0, 1, 2))
        for (indexes in combinations) {
            val overlapping = JsonObject(indexes.flatMap { wire[it].entries }.associate { it.key to it.value })
            val error =
                assertFailsWith<IllegalArgumentException>("ambiguous part $indexes") {
                    codec.decodeStep(overlapping.toString(), definition, version)
                }
            assertEquals("a step cannot have multiple outcomes (at step)", error.message)
            val malformed = JsonObject(document + ("steps" to JsonArray(listOf(overlapping))))
            val decoded = assertIs<DecodedRecording.Invalid<Int, Tick, String, Empty>>(codec.decode(malformed.toString()))
            assertEquals(RecordingLocation.Part("step 0"), decoded.location)
            assertEquals("a step cannot have multiple outcomes", decoded.reason)
        }
    }

    @Test
    fun malformedCheckpointJsonKeepsThePublicFormatErrorWithoutAnInternalCause() {
        val error = assertFailsWith<IllegalArgumentException> { codec.decodeCheckpoint("{", definition, version) }

        assertTrue(error.message.orEmpty().startsWith("not a checkpoint of format 8: "))
        assertNull(error.cause)
    }
}
