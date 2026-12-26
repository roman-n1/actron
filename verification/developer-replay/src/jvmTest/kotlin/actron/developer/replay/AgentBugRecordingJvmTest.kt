@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package actron.developer.replay

import actron.core.Action
import actron.core.Event
import actron.statechart.ActionMatcher
import actron.statechart.AtomicState
import actron.statechart.CompoundState
import actron.statechart.EffectKey
import actron.statechart.StateChartDefinition
import actron.statechart.StateId
import actron.statechart.Transition
import actron.statechart.Trigger
import actron.statechart.machine.CommandHandler
import actron.statechart.machine.ConcurrencyPolicy
import actron.statechart.machine.DefinitionId
import actron.statechart.machine.DefinitionVersion
import actron.statechart.machine.IgnoreReason
import actron.statechart.machine.LaneId
import actron.statechart.machine.Machine
import actron.statechart.machine.MachineInput
import actron.statechart.machine.MachineSnapshot
import actron.statechart.machine.MachineStore
import actron.statechart.test.VirtualMachineClock
import actron.timetravel.DecodedRecording
import actron.timetravel.HistoryDetails
import actron.timetravel.HistoryRecordingCodec
import actron.timetravel.HistoryTimeline
import actron.timetravel.MachineRecorder
import actron.timetravel.RecordedStep
import actron.timetravel.Recording
import actron.timetravel.RecordingCodec
import actron.timetravel.ReplaySession
import actron.timetravel.ReplayStep
import actron.timetravel.recordInputs
import actron.timetravel.recording
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

/** A tester exports a synthetic issue from a real Store; an agent imports it into a pure replay session. */
class AgentBugRecordingJvmTest {
    @Serializable
    data class Context(
        val query: String = "",
        val items: List<String> = emptyList(),
        val timeouts: Int = 0,
    )

    @Serializable
    sealed interface Input : Action {
        @Serializable
        data class Search(
            val query: String,
        ) : Input

        @Serializable
        data class Answer(
            val items: List<String>,
        ) : Input
    }

    @Serializable
    data class Fetch(
        val query: String,
    )

    @Serializable
    data object Shown : Event

    private val root = StateId("Root")
    private val idle = StateId("Idle")
    private val loading = StateId("Loading")
    private val content = StateId("Content")

    private val chart =
        StateChartDefinition(
            root,
            listOf(CompoundState(root, initial = idle), AtomicState(idle, parent = root), AtomicState(loading, parent = root), AtomicState(content, parent = root)),
            listOf(
                Transition(idle, loading, ActionMatcher.of<Input.Search>("Search"), effect = EffectKey("query")),
                Transition(loading, loading, ActionMatcher.of<Input.Search>("Search"), effect = EffectKey("query")),
                Transition(content, loading, ActionMatcher.of<Input.Search>("Search"), effect = EffectKey("query")),
                Transition(loading, content, ActionMatcher.of<Input.Answer>("Answer"), effect = EffectKey("store")),
                Transition(loading, idle, Trigger.After(500.milliseconds), effect = EffectKey("timeout")),
            ),
        )
    private val codec = RecordingCodec(Context.serializer(), Input.serializer(), Fetch.serializer(), Shown.serializer())
    private val snapshotJson = Json { encodeDefaults = true }

    private fun machine(
        loseItems: Boolean = false,
        version: String = "1",
        definition: String = "synthetic-search",
    ) = Machine<Context, Input, Fetch, Shown>(DefinitionId(definition), DefinitionVersion(version), chart) {
        effect("query") { context, action -> context.copy(query = (action as Input.Search).query) }
        effect("store") { context, action -> context.copy(items = if (loseItems) emptyList() else (action as Input.Answer).items) }
        effect("timeout") { context, _ -> context.copy(timeouts = context.timeouts + 1) }
        onEnter(loading) { command(Fetch(context.query), LaneId("search"), ConcurrencyPolicy.Latest) }
        onEnter(content) { event(Shown) }
    }

    private suspend fun TestScope.capture(machine: Machine<Context, Input, Fetch, Shown>): Recording<Context, Input, Fetch, Shown> {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(dispatcher + SupervisorJob())
        val recorder = MachineRecorder(machine, Context())
        val handler =
            CommandHandler<Fetch, Input> { command, results ->
                try {
                    delay(if (command.command.query == "slow") 1000.milliseconds else 100.milliseconds)
                    results.result(Input.Answer(listOf(command.command.query)))
                } catch (cancelled: CancellationException) {
                    results.result(Input.Answer(listOf("late-" + command.command.query)))
                    throw cancelled
                }
            }
        val store = MachineStore(machine, Context(), handler, scope, VirtualMachineClock(testScheduler), dispatcher, observers = listOf(recorder))
        try {
            store.start()
            runCurrent()
            store.dispatch(Input.Search("cats"))
            advanceTimeBy(50.milliseconds)
            runCurrent()
            store.dispatch(Input.Search("dogs"))
            advanceTimeBy(150.milliseconds)
            runCurrent()
            assertTrue(store.currentState.isActive(content))
            store.dispatch(Input.Search("slow"))
            advanceTimeBy(600.milliseconds)
            runCurrent()
            assertTrue(store.currentState.isActive(idle))
            return recorder.recording()
        } finally {
            store.close()
            scope.cancel()
        }
    }

    // Only the caller-selected file is read. A read limit is enforced before decoding, not merely
    // using the file's metadata. No file name, path or executable is taken from the recording.
    private fun importSelectedFile(file: Path): Recording<Context, Input, Fetch, Shown> {
        val stream: InputStream = Files.newInputStream(file)
        val bytes: ByteArray =
            stream.use { input: InputStream ->
                val read: ByteArray = input.readNBytes(524_289)
                read
            }
        require(bytes.size <= 524_288) { "Recording exceeds 512 KiB" }
        val decoded = codec.decode(bytes.decodeToString(throwOnInvalidSequence = true))
        return when (decoded) {
            is DecodedRecording.Decoded -> decoded.recording
            is DecodedRecording.Invalid -> error("Invalid typed recording")
            is DecodedRecording.Unsupported -> error("Unsupported typed recording format")
        }
    }

    private fun snapshotData(snapshot: MachineSnapshot<Context>): JsonObject {
        val context = snapshot.context
        require(context.query in setOf("", "cats", "dogs", "slow"))
        require(context.items.all { it in setOf("cats", "dogs", "slow", "late-cats", "late-dogs", "late-slow") })
        require(context.timeouts in 0..1)
        val active =
            snapshot.configuration.active
                .map { it.toString() }
                .sorted()
        require(active.all { it in setOf("Root", "Idle", "Loading", "Content") })
        return buildJsonObject {
            put("active", JsonArray(active.map { JsonPrimitive(it) }))
            put("context", snapshotJson.encodeToJsonElement(Context.serializer(), context))
        }
    }

    private fun inputKind(input: MachineInput<Input>): String =
        when (input) {
            is MachineInput.Start -> {
                "start"
            }

            is MachineInput.Dispatch -> {
                val action = input.action
                require(action is Input.Search && action.query in setOf("cats", "dogs", "slow"))
                "dispatch"
            }

            is MachineInput.CommandResult -> {
                val action = input.action
                require(action is Input.Answer && action.items.all { it in setOf("cats", "dogs", "slow", "late-cats", "late-dogs", "late-slow") })
                "command_result"
            }

            is MachineInput.CommandCompleted -> {
                "command_completed"
            }

            is MachineInput.CommandAbandoned -> {
                "command_abandoned"
            }

            is MachineInput.TimerFired -> {
                "timer_fired"
            }

            else -> {
                error("Unsupported synthetic input")
            }
        }

    internal fun inspectSelected(file: Path): JsonObject {
        val admitted = mutableListOf<Recording<Context, Input, Fetch, Shown>>()
        val registration =
            TypedReplayRegistration(
                ReplayDefinitionKey("synthetic-search", "1"),
                codec,
                listOf(NamedReplayMachine("recorded", machine(loseItems = true)), NamedReplayMachine("candidate", machine())),
                ::snapshotData,
            ) { recording ->
                require(recording.length in 1..64)
                recording.steps.forEach {
                    inputKind(it.input) // Validate fixture-only input values before any source export.
                    require(it !is RecordedStep.Failed)
                }
                admitted += recording
            }
        val historyCodec = HistoryRecordingCodec("synthetic-display/1", String.serializer())
        val history =
            HistoryViewRegistration(historyCodec) { entry ->
                require(entry.snapshot == "synthetic")
                buildJsonObject { put("label", "synthetic") }
            }
        val registry = DeveloperReplayRegistry(listOf(registration), listOf(history), ReplayAdmissionLimits(entries = 64))
        val report = registry.inspectSelected(file)
        val encoded = report.toDeveloperReport()
        if (report !is DeveloperReplayAdmission.Typed) return encoded
        val recording = admitted.single()
        assertIs<ReplayCheckView.Matched>(report.checks[0].result)
        val verification = report.checks[1].result
        if (verification !is ReplayCheckView.Diverged) return encoded
        // Explicit fixture-only business oracle; generic divergence never generates an assertion on its own.
        require(Json.decodeFromJsonElement(Context.serializer(), verification.actual.getValue("context")).items == listOf("dogs"))
        return JsonObject(
            encoded + (
                "regression" to
                    buildJsonObject {
                        put("oracle", "synthetic_expected_dogs")
                        put("language", "kotlin")
                        put("source", generatedRegression(recording, verification.position))
                    }
            ),
        )
    }

    private fun exportDisplay(file: Path) {
        val history = HistoryTimeline<String>(2)
        val machine = history.machine("Synthetic display")
        repeat(3) {
            history.append(machine, 0, HistoryDetails("synthetic", "Action", "Handled", emptyList(), emptyList()), "synthetic")
        }
        val historyCodec = HistoryRecordingCodec("synthetic-display/1", String.serializer())
        Files.write(file, historyCodec.encode(history.recording("synthetic-display/1", { it })))
    }

    internal fun inspectMasked(file: Path): JsonObject {
        val registration =
            TypedReplayRegistration(
                ReplayDefinitionKey("synthetic-search", "1"),
                codec,
                listOf(NamedReplayMachine("recorded", machine(loseItems = true)), NamedReplayMachine("candidate", machine())),
                { snapshot ->
                    buildJsonObject {
                        put(
                            "active",
                            JsonArray(
                                snapshot.configuration.active
                                    .map { JsonPrimitive(it.value) }
                                    .sortedBy { it.content },
                            ),
                        )
                    }
                },
            )
        return DeveloperReplayRegistry(listOf(registration), emptyList()).inspectSelected(file).toDeveloperReport()
    }

    private fun generatedRegression(
        recording: Recording<Context, Input, Fetch, Shown>,
        position: Int,
    ): String {
        val encoded: String = Base64.getEncoder().encodeToString(codec.encode(recording).encodeToByteArray())
        require(encoded.length <= 32_768)
        return buildString {
            appendLine("package actron.developer.replay")
            appendLine("import kotlin.test.Test")
            appendLine("class GeneratedSyntheticBugRegressionTest {")
            appendLine("    @Test fun recordedAnswerMustBeRetained() {")
            appendLine("        val recording = listOf(")
            encoded.chunked(120).forEach { appendLine("            \"$it\",") }
            appendLine("        ).joinToString(\"\")")
            appendLine("        AgentBugRecordingJvmTest.assertGeneratedRegression(recording, $position, \"dogs\")")
            appendLine("    }")
            appendLine("}")
        }
    }

    companion object {
        @JvmStatic
        fun assertGeneratedRegression(
            encodedRecording: String,
            position: Int,
            expectedItem: String,
        ) {
            val fixture = AgentBugRecordingJvmTest()
            val decoded = fixture.codec.decode(Base64.getDecoder().decode(encodedRecording).decodeToString())
            val recording = assertIs<DecodedRecording.Decoded<Context, Input, Fetch, Shown>>(decoded).recording
            val candidate = fixture.machine(loseItems = java.lang.Boolean.getBoolean("actron.syntheticBug"))
            val result = candidate.recordInputs(recording.start, recording.steps.take(position + 1).map { it.input })
            assertEquals(listOf(expectedItem), result.snapshotAt(result.length).context.items)
        }

        /** Developer fixture only: command selected before process launch, never by an MCP request. */
        @JvmStatic
        fun main(args: Array<String>) {
            require(args.size == 2)
            val fixture = AgentBugRecordingJvmTest()
            val file: Path = Path.of(args[1])
            when (args[0]) {
                "export" -> {
                    runTest {
                        val recording = with(fixture) { capture(machine(loseItems = true)) }
                        Files.writeString(file, fixture.codec.encode(recording))
                    }
                }

                "export-display" -> {
                    fixture.exportDisplay(file)
                }

                "inspect" -> {
                    println(fixture.inspectSelected(file))
                }

                "generate" -> {
                    println(((fixture.inspectSelected(file).getValue("regression") as JsonObject).getValue("source") as JsonPrimitive).content)
                }

                else -> {
                    error("Unsupported fixture mode")
                }
            }
        }
    }

    @Test
    fun exportedBugCanBeWalkedReproducedAndDiagnosed() =
        runTest {
            val buggy = machine(loseItems = true)
            val original = capture(buggy)
            val file: Path = Files.createTempFile("actron-synthetic-bug-", ".json")
            try {
                Files.writeString(file, codec.encode(original))
                val imported = importSelectedFile(file)
                assertEquals(codec.encode(original), codec.encode(imported))
                assertTrue(imported.steps.any { it is RecordedStep.Ignored && it.reason == IgnoreReason.StaleCommand })
                assertTrue(imported.steps.any { it.input is MachineInput.TimerFired })

                val replay = ReplaySession(buggy, imported)
                repeat(imported.length) { index ->
                    assertEquals(index, replay.position)
                    assertEquals(imported.snapshotAt(index), replay.snapshot)
                    assertIs<ReplayStep.Matched<Context, Input, Fetch, Shown>>(replay.stepForward())
                }
                assertIs<ReplayStep.Finished<Context, Input, Fetch, Shown>>(replay.stepForward())
                assertEquals(emptyList(), replay.snapshot.context.items)
                assertEquals(1, replay.snapshot.context.timeouts)
                assertTrue(replay.stepBackward())
                replay.seek(imported.length)

                // The same version with the correction has a precise first point of divergence.
                val fixed = ReplaySession(machine(), imported)
                val divergentIndex = imported.steps.indexOfFirst { it.input is MachineInput.CommandResult<*> && it is RecordedStep.Committed }
                assertTrue(divergentIndex >= 0)
                repeat(divergentIndex) { assertIs<ReplayStep.Matched<Context, Input, Fetch, Shown>>(fixed.stepForward()) }
                val mismatch = assertIs<ReplayStep.Diverged<Context, Input, Fetch, Shown>>(fixed.stepForward()).mismatch
                assertEquals(divergentIndex, mismatch.position)
                assertEquals(divergentIndex, fixed.position)
                assertTrue(mismatch.differences.any { it.startsWith("context:") })
                assertEquals(listOf("dogs"), mismatch.actual.snapshot.context.items)
                assertFailsWith<IllegalArgumentException> { ReplaySession(machine(version = "2"), imported) }
                assertFailsWith<IllegalArgumentException> { ReplaySession(machine(definition = "other"), imported) }
                println("Typed bug replay: ${imported.length} steps, first divergence at ${mismatch.position}: ${mismatch.describe()}")

                // Regression test uses the same deterministic virtual-clock scenario and test double.
                val corrected = capture(machine())
                assertEquals(listOf("dogs"), corrected.snapshotAt(corrected.length).context.items)
                assertTrue(corrected.steps.any { it is RecordedStep.Ignored && it.reason == IgnoreReason.StaleCommand })
                assertEquals(1, corrected.snapshotAt(corrected.length).context.timeouts)
            } finally {
                Files.deleteIfExists(file)
            }
        }

    @Test
    fun importRejectsMalformedUnsupportedAndOversizedArtifacts() {
        val file: Path = Files.createTempFile("actron-invalid-bug-", ".json")
        try {
            Files.writeString(file, """{"formatVersion":999}""")
            assertEquals("Unsupported typed recording format", assertFailsWith<IllegalStateException> { importSelectedFile(file) }.message)
            val display = HistoryTimeline<String>()
            display.append(display.machine("Search"), 0, HistoryDetails("Search", "Action", "Handled", emptyList(), emptyList()), "redacted")
            val displayCodec = HistoryRecordingCodec("synthetic-display/1", String.serializer())
            Files.write(file, displayCodec.encode(display.recording("synthetic-display/1", { it })))
            assertEquals("Invalid typed recording", assertFailsWith<IllegalStateException> { importSelectedFile(file) }.message)
            Files.writeString(file, "{broken")
            assertEquals("Invalid typed recording", assertFailsWith<IllegalStateException> { importSelectedFile(file) }.message)
            Files.write(file, ByteArray(524_289))
            assertFailsWith<IllegalArgumentException> { importSelectedFile(file) }
        } finally {
            Files.deleteIfExists(file)
        }
    }
}

/** Explicit trusted test-host entrypoint: the server supplies only the owner-selected artifact. */
object SyntheticReplayHost {
    @JvmStatic
    fun main(args: Array<String>) {
        val file: Path = Path.of(args.single())
        println(AgentBugRecordingJvmTest().inspectSelected(file))
    }
}

/** Same actual typed fixture, deliberately more restrictive app-owned projection and no source oracle. */
object MaskedSyntheticReplayHost {
    @JvmStatic
    fun main(args: Array<String>) {
        val file: Path = Path.of(args.single())
        println(AgentBugRecordingJvmTest().inspectMasked(file))
    }
}
