package actron.developer.replay

import actron.core.Action
import actron.core.Event
import actron.statechart.ActionMatcher
import actron.statechart.AtomicState
import actron.statechart.EffectKey
import actron.statechart.StateChartDefinition
import actron.statechart.StateId
import actron.statechart.Transition
import actron.statechart.machine.DefinitionId
import actron.statechart.machine.DefinitionVersion
import actron.statechart.machine.Machine
import actron.statechart.machine.MachineInput
import actron.statechart.machine.MachineTime
import actron.timetravel.HistoryDetails
import actron.timetravel.HistoryRecordingCodec
import actron.timetravel.HistoryTimeline
import actron.timetravel.Recording
import actron.timetravel.RecordingCodec
import actron.timetravel.recordInputs
import actron.timetravel.recording
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

class DeveloperReplayRegistryTest {
    @Serializable
    data class Add(
        val count: Int,
        val privateNote: String,
    ) : Action

    @Serializable
    data class Switch(
        val privateValue: String,
    ) : Action

    @Serializable
    data object Done : Event

    private val secret = "private-fixture-payload"
    private val latchSecret = "SECRET1"
    private val counterKey = ReplayDefinitionKey("counter-fixture", "1")
    private val latchKey = ReplayDefinitionKey("latch-fixture", "2")
    private val countCodec = RecordingCodec(Int.serializer(), Add.serializer(), Unit.serializer(), Done.serializer())
    private val latchCodec = RecordingCodec(String.serializer(), Switch.serializer(), Unit.serializer(), Done.serializer())
    private val displayCodec = HistoryRecordingCodec("display/1", String.serializer())

    private fun counter(
        delta: Int = 0,
        emitEffect: Boolean = false,
        version: String = counterKey.version,
    ): Machine<Int, Add, Unit, Done> {
        val count = StateId("Count")
        val chart = StateChartDefinition(count, listOf(AtomicState(count)), listOf(Transition(count, count, ActionMatcher.of<Add>("Add"), effect = EffectKey("add"))))
        return Machine(DefinitionId(counterKey.definition), DefinitionVersion(version), chart) {
            effect("add") { context, action -> context + (action as Add).count + delta }
            if (emitEffect) onEnter(count) { event(Done) }
        }
    }

    private fun latch(retainsValue: Boolean = true): Machine<String, Switch, Unit, Done> {
        val waiting = StateId("Waiting")
        val ready = StateId("Ready")
        val chart = StateChartDefinition(waiting, listOf(AtomicState(waiting), AtomicState(ready)), listOf(Transition(waiting, ready, ActionMatcher.of<Switch>("Switch"), effect = EffectKey("retain"))))
        return Machine(DefinitionId(latchKey.definition), DefinitionVersion(latchKey.version), chart) {
            effect("retain") { _, action -> if (retainsValue) (action as Switch).privateValue else "SECRET2" }
        }
    }

    private fun counterRecording(): Recording<Int, Add, Unit, Done> {
        val original = counter()
        return original.recordInputs(
            original.initialSnapshot(0),
            listOf(MachineInput.Start(MachineTime.Zero), MachineInput.Dispatch(Add(2, secret), MachineTime(12.milliseconds))),
        )
    }

    private fun latchRecording(): Recording<String, Switch, Unit, Done> {
        val original = latch()
        return original.recordInputs(
            original.initialSnapshot("initial"),
            listOf(MachineInput.Start(MachineTime.Zero), MachineInput.Dispatch(Switch(latchSecret), MachineTime(5.milliseconds))),
        )
    }

    private fun counterRegistration() =
        TypedReplayRegistration(
            counterKey,
            countCodec,
            listOf(
                NamedReplayMachine("recorded", counter()),
                NamedReplayMachine("alternate", counter(delta = 1)),
                NamedReplayMachine("extra-effect", counter(emitEffect = true)),
            ),
            { snapshot -> buildJsonObject { put("count", snapshot.context) } },
        )

    private fun registry(limits: ReplayAdmissionLimits = ReplayAdmissionLimits()) =
        DeveloperReplayRegistry(
            listOf(
                counterRegistration(),
                TypedReplayRegistration(
                    latchKey,
                    latchCodec,
                    listOf(NamedReplayMachine("recorded", latch()), NamedReplayMachine("alternate", latch(retainsValue = false))),
                    { snapshot -> buildJsonObject { put("length", snapshot.context.length) } },
                ),
            ),
            listOf(HistoryViewRegistration(displayCodec) { entry -> buildJsonObject { put("length", entry.snapshot.length) } }),
            limits,
        )

    private fun withArtifact(
        bytes: ByteArray,
        inspect: (Path) -> Unit,
    ) {
        val file: Path = Files.createTempFile("actron-admission-", ".json")
        try {
            Files.write(file, bytes)
            inspect(file)
        } finally {
            Files.deleteIfExists(file)
        }
    }

    @Test
    fun twoDefinitionsUseTheirOwnCodecsAndActualReplayWithRedactedProjection() {
        val ownerRegistry = registry()
        withArtifact(countCodec.encode(counterRecording()).encodeToByteArray()) { file ->
            val typed = assertIs<DeveloperReplayAdmission.Typed>(ownerRegistry.inspectSelected(file))
            assertEquals(counterKey, typed.key)
            assertEquals(ReplayTraceOrigin.InitialSnapshot, typed.origin)
            assertEquals(2, typed.steps.size)
            assertEquals(12L, typed.steps.last().timeMillis)
            assertEquals(ReplayCheckView.Matched(2), typed.checks.first().result)
            val delta = assertIs<ReplayCheckView.Diverged>(typed.checks[1].result)
            assertEquals(1, delta.position)
            assertEquals(buildJsonObject { put("count", 2) }, delta.recorded)
            assertEquals(buildJsonObject { put("count", 3) }, delta.actual)
            val effect = assertIs<ReplayCheckView.Diverged>(typed.checks[2].result)
            assertEquals(0, effect.position)
            assertTrue(effect.identicalProjection)
            assertTrue(ReplayDifferenceKind.EffectIntent in effect.categories)
            assertFalse(typed.toString().contains(secret))
        }
        withArtifact(latchCodec.encode(latchRecording()).encodeToByteArray()) { file ->
            val typed = assertIs<DeveloperReplayAdmission.Typed>(ownerRegistry.inspectSelected(file))
            assertEquals(latchKey, typed.key)
            assertEquals(ReplayCheckView.Matched(2), typed.checks.first().result)
            val delta = assertIs<ReplayCheckView.Diverged>(typed.checks.last().result)
            assertEquals(1, delta.position)
            assertEquals(buildJsonObject { put("length", latchSecret.length) }, delta.recorded)
            assertEquals(buildJsonObject { put("length", latchSecret.length) }, delta.actual)
            assertTrue(delta.identicalProjection)
            assertEquals(listOf(ReplayDifferenceKind.Context), delta.categories)
            assertFalse(typed.toString().contains(latchSecret))
            assertFalse(typed.toString().contains("SECRET2"))
            assertEquals(buildJsonObject { put("length", latchSecret.length) }, typed.steps.last().after)
            assertFalse(typed.toString().contains(secret))
        }
    }

    @Test
    fun retainedCheckpointDoesNotClaimBeginningOfHistory() {
        val complete = counterRecording()
        val retained = complete.since(complete.checkpointAt(1))
        withArtifact(countCodec.encode(retained).encodeToByteArray()) { file ->
            val typed = assertIs<DeveloperReplayAdmission.Typed>(registry().inspectSelected(file))
            assertEquals(ReplayTraceOrigin.RetainedCheckpoint, typed.origin)
            assertEquals(1, typed.steps.size)
            assertEquals(ReplayCheckView.Matched(1), typed.checks.first().result)
        }
    }

    @Test
    fun historyRemainsViewOnlyAndReportsOnlyKnownGaps() {
        val timeline = HistoryTimeline<String>()
        val machine = timeline.machine("fixture")
        repeat(5) { timeline.append(machine, 0, HistoryDetails(secret, "Action", "Handled", emptyList(), emptyList()), secret) }
        val display = timeline.recording("display/1", { it })
        val missing = display.copy(entries = listOf(display.entries[1], display.entries[4]))
        withArtifact(displayCodec.encode(missing)) { file ->
            val result = assertIs<DeveloperReplayAdmission.ViewOnly>(registry().inspectSelected(file))
            assertEquals(listOf(2L, 5L), result.entries.map { it.sequence })
            assertEquals(listOf(HistoryGapView(1, 1), HistoryGapView(3, 4)), result.knownGaps)
            assertFalse(result.toString().contains(secret))
            assertEquals(buildJsonObject { put("length", secret.length) }, result.entries.first().display)
        }
    }

    @Test
    fun rejectsUnknownWrongMalformedAmbiguousAndBoundedArtifacts() {
        val canonical = countCodec.encode(counterRecording())
        val ownerRegistry = registry()
        val cases =
            listOf(
                canonical.replaceFirst("\"version\":\"1\"", "\"version\":\"9\"") to ReplayRejection.UnknownDefinitionVersion,
                canonical.replaceFirst("\"definition\":\"counter-fixture\"", "\"definition\":\"unknown\"") to ReplayRejection.UnknownDefinitionVersion,
                canonical.replaceFirst("\"formatVersion\":8", "\"formatVersion\":999") to ReplayRejection.UnsupportedFormat,
                canonical.replaceFirst("\"version\":\"1\"", "\"version\":\"1\",\"version\":\"1\"") to ReplayRejection.InvalidArtifact,
                "{broken" to ReplayRejection.InvalidArtifact,
                "{\"format\":1,\"schema\":\"unknown\"}" to ReplayRejection.UnknownHistorySchema,
                "[".repeat(65) + "]".repeat(65) to ReplayRejection.TooDeep,
            )
        cases.forEach { (text, reason) ->
            withArtifact(text.encodeToByteArray()) { file ->
                assertEquals(DeveloperReplayAdmission.Rejected(reason), ownerRegistry.inspectSelected(file), reason.name)
            }
        }
        withArtifact(byteArrayOf(0xff.toByte())) { file ->
            assertEquals(DeveloperReplayAdmission.Rejected(ReplayRejection.InvalidArtifact), ownerRegistry.inspectSelected(file))
        }
        withArtifact(canonical.encodeToByteArray()) { file ->
            assertEquals(
                DeveloperReplayAdmission.Rejected(ReplayRejection.TooLarge),
                registry(ReplayAdmissionLimits(bytes = 16)).inspectSelected(file),
            )
            assertEquals(
                DeveloperReplayAdmission.Rejected(ReplayRejection.TooManyEntries),
                registry(ReplayAdmissionLimits(entries = 1)).inspectSelected(file),
            )
            assertEquals(
                DeveloperReplayAdmission.Rejected(ReplayRejection.ProjectionRejected),
                registry(ReplayAdmissionLimits(projectionBytes = 2)).inspectSelected(file),
            )
        }
        val directory: Path = Files.createTempDirectory("actron-admission-dir-")
        try {
            assertEquals(DeveloperReplayAdmission.Rejected(ReplayRejection.NotRegularFile), ownerRegistry.inspectSelected(directory))
        } finally {
            Files.deleteIfExists(directory)
        }
        assertFailsWith<IllegalArgumentException> { DeveloperReplayRegistry(listOf(counterRegistration(), counterRegistration()), emptyList()) }
        assertFailsWith<IllegalArgumentException> {
            TypedReplayRegistration(counterKey, countCodec, listOf(NamedReplayMachine("wrong", counter(version = "9"))), { buildJsonObject {} })
        }
        assertTrue(canonical.contains(secret), "Test deliberately uses raw data before the approved projection")
    }
}
