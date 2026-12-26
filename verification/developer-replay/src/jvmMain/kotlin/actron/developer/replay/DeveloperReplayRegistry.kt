package actron.developer.replay

import actron.core.Action
import actron.core.Event
import actron.statechart.machine.DecisionOutcome
import actron.statechart.machine.IgnoreReason
import actron.statechart.machine.Machine
import actron.statechart.machine.MachineInput
import actron.statechart.machine.MachineSnapshot
import actron.timetravel.DecodedRecording
import actron.timetravel.HistoryRecord
import actron.timetravel.HistoryRecordingCodec
import actron.timetravel.RECORDING_FORMAT_VERSION
import actron.timetravel.RecordedStep
import actron.timetravel.Recording
import actron.timetravel.RecordingCodec
import actron.timetravel.ReplaySession
import actron.timetravel.ReplayVerification
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/** Checkout-only adapter boundary: application code registers trusted pure definitions and projections. */
data class ReplayDefinitionKey(
    val definition: String,
    val version: String,
)

data class ReplayAdmissionLimits(
    val bytes: Int = 512 * 1024,
    val entries: Int = 512,
    val depth: Int = 64,
    val projectionBytes: Int = 4096,
) {
    init {
        require(bytes in 1 until Int.MAX_VALUE && entries > 0 && depth > 0 && projectionBytes > 0)
    }
}

enum class ReplayRejection {
    NotRegularFile,
    Unreadable,
    TooLarge,
    TooManyEntries,
    TooDeep,
    InvalidArtifact,
    UnsupportedFormat,
    UnknownDefinitionVersion,
    UnknownHistorySchema,
    ProjectionRejected,
}

enum class ReplayTraceOrigin {
    InitialSnapshot,
    RetainedCheckpoint,
}

enum class RecordedOutcomeView {
    Handled,
    Ignored,
    IgnoredStale,
    Failed,
}

data class ReplayStepView(
    val position: Int,
    val time: String,
    val timeMillis: Long,
    val inputKind: String,
    val outcome: RecordedOutcomeView,
    val before: JsonObject,
    val after: JsonObject,
)

/** Safe semantic labels for the fields actually compared by ReplayComparison. */
enum class ReplayDifferenceKind(
    val code: String,
) {
    Outcome("outcome"),
    IgnoreReason("ignore_reason"),
    FailureType("failure_type"),
    TimerDeadline("timer_deadline"),
    Revision("revision"),
    Configuration("configuration"),
    Context("context"),
    Activations("activations"),
    RegisteredCommands("registered_commands"),
    ScheduledTimers("scheduled_timers"),
    Counters("counters"),
    Transitions("transitions"),
    Exited("exited"),
    Entered("entered"),
    CommandIntent("command_intent"),
    CancelledScopes("cancelled_scopes"),
    TimerScheduledIntent("timer_scheduled_intent"),
    TimerCancelledIntent("timer_cancelled_intent"),
    EffectIntent("effect_intent"),
    Unclassified("unclassified"),
}

sealed interface ReplayCheckView {
    data class Matched(
        val count: Int,
    ) : ReplayCheckView

    data class Diverged(
        val position: Int,
        val recorded: JsonObject,
        val actual: JsonObject,
        val recordedOutcome: RecordedOutcomeView,
        val actualOutcome: RecordedOutcomeView,
        val categories: List<ReplayDifferenceKind>,
    ) : ReplayCheckView {
        val identicalProjection: Boolean get() = recorded == actual
    }
}

data class NamedReplayCheck(
    val label: String,
    val result: ReplayCheckView,
)

data class HistoryGapView(
    val first: Long,
    val last: Long,
)

data class HistoryEntryView(
    val sequence: Long,
    val display: JsonObject,
)

sealed interface DeveloperReplayAdmission {
    data class Typed(
        val key: ReplayDefinitionKey,
        val origin: ReplayTraceOrigin,
        val steps: List<ReplayStepView>,
        val checks: List<NamedReplayCheck>,
    ) : DeveloperReplayAdmission

    /** No executable inputs, no claim of completeness, and no inferred trailing gap. */
    data class ViewOnly(
        val schema: String,
        val entries: List<HistoryEntryView>,
        val knownGaps: List<HistoryGapView>,
    ) : DeveloperReplayAdmission

    data class Rejected(
        val reason: ReplayRejection,
    ) : DeveloperReplayAdmission
}

sealed interface RegisteredTypedReplay {
    val key: ReplayDefinitionKey

    fun inspect(
        canonical: String,
        limits: ReplayAdmissionLimits,
    ): DeveloperReplayAdmission
}

sealed interface RegisteredHistoryView {
    val schema: String

    fun inspect(
        canonical: ByteArray,
        limits: ReplayAdmissionLimits,
    ): DeveloperReplayAdmission
}

data class NamedReplayMachine<C : Any, A : Action, CMD : Any, E : Event>(
    val label: String,
    val machine: Machine<C, A, CMD, E>,
)

/**
 * The caller owns the serializers and the approved display projection. No command handler,
 * Store, clock, reflection, or arbitrary class loading is available here.
 * Every registered rule must obey Actron's pure-machine contract.
 */
class TypedReplayRegistration<C : Any, A : Action, CMD : Any, E : Event>(
    override val key: ReplayDefinitionKey,
    private val codec: RecordingCodec<C, A, CMD, E>,
    machines: List<NamedReplayMachine<C, A, CMD, E>>,
    private val project: (MachineSnapshot<C>) -> JsonObject,
    // Optional host-local owner callback. The raw typed recording never enters an adapter report.
    private val onAdmitted: (Recording<C, A, CMD, E>) -> Unit = {},
) : RegisteredTypedReplay {
    private val candidates = machines.toList()

    init {
        require(candidates.isNotEmpty())
        require(candidates.all { it.label.isNotBlank() } && candidates.map { it.label }.distinct().size == candidates.size)
        require(candidates.all { it.machine.id.value == key.definition && it.machine.version.value == key.version })
    }

    override fun inspect(
        canonical: String,
        limits: ReplayAdmissionLimits,
    ): DeveloperReplayAdmission =
        when (val decoded = codec.decode(canonical)) {
            is DecodedRecording.Invalid -> DeveloperReplayAdmission.Rejected(ReplayRejection.InvalidArtifact)
            is DecodedRecording.Unsupported -> DeveloperReplayAdmission.Rejected(ReplayRejection.UnsupportedFormat)
            is DecodedRecording.Decoded -> inspectDecoded(decoded.recording, canonical, limits)
        }

    private fun inspectDecoded(
        recording: Recording<C, A, CMD, E>,
        canonical: String,
        limits: ReplayAdmissionLimits,
    ): DeveloperReplayAdmission {
        require(recording.definition.value == key.definition && recording.version.value == key.version)
        if (recording.length > limits.entries) return DeveloperReplayAdmission.Rejected(ReplayRejection.TooManyEntries)
        // The actual exporter is canonical. Reject duplicate keys and rewritten ambiguous input.
        require(codec.encode(recording) == canonical)
        val steps =
            recording.steps.mapIndexed { position, step ->
                ReplayStepView(
                    position,
                    step.input.now.sinceStart
                        .toString(),
                    step.input.now.sinceStart.inWholeMilliseconds,
                    inputKind(step.input),
                    step.outcomeView(),
                    display(recording.snapshotAt(position), limits),
                    display(recording.snapshotAt(position + 1), limits),
                )
            }
        val checks = candidates.map { NamedReplayCheck(it.label, compare(it.machine, recording, limits)) }
        val origin = if (recording.initial.isStarted || recording.initial.revision > 0) ReplayTraceOrigin.RetainedCheckpoint else ReplayTraceOrigin.InitialSnapshot
        onAdmitted(recording)
        return DeveloperReplayAdmission.Typed(key, origin, steps, checks)
    }

    private fun display(
        snapshot: MachineSnapshot<C>,
        limits: ReplayAdmissionLimits,
    ): JsonObject = boundedProjection(limits) { project(snapshot) }

    private fun compare(
        machine: Machine<C, A, CMD, E>,
        recording: Recording<C, A, CMD, E>,
        limits: ReplayAdmissionLimits,
    ): ReplayCheckView =
        when (val verification = ReplaySession(machine, recording).verification()) {
            ReplayVerification.Passed -> {
                ReplayCheckView.Matched(recording.length)
            }

            is ReplayVerification.Diverged -> {
                val difference = verification.mismatch
                // Do not export ReplayMismatch.describe(): it can include raw action and context payloads.
                ReplayCheckView.Diverged(
                    difference.position,
                    display(recording.snapshotAt(difference.position + 1), limits),
                    display(difference.actual.snapshot, limits),
                    difference.expected.outcomeView(),
                    difference.actual.outcome.outcomeView(),
                    difference.differences.map(::differenceKind).distinct(),
                )
            }
        }
}

class HistoryViewRegistration<S : Any>(
    private val codec: HistoryRecordingCodec<S>,
    private val project: (HistoryRecord<S>) -> JsonObject,
) : RegisteredHistoryView {
    override val schema: String get() = codec.schema

    override fun inspect(
        canonical: ByteArray,
        limits: ReplayAdmissionLimits,
    ): DeveloperReplayAdmission {
        val recording = codec.decode(canonical)
        if (recording.entries.size > limits.entries) return DeveloperReplayAdmission.Rejected(ReplayRejection.TooManyEntries)
        require(codec.encode(recording).contentEquals(canonical))
        var previous = 0L
        val gaps =
            buildList {
                recording.entries.forEach { entry ->
                    if (entry.id > previous + 1) add(HistoryGapView(previous + 1, entry.id - 1))
                    previous = entry.id
                }
            }
        return DeveloperReplayAdmission.ViewOnly(
            schema,
            recording.entries.map { HistoryEntryView(it.id, boundedProjection(limits) { project(it) }) },
            gaps,
        )
    }
}

private class ProjectionRejected : RuntimeException()

private fun boundedProjection(
    limits: ReplayAdmissionLimits,
    project: () -> JsonObject,
): JsonObject =
    try {
        val projection = project()
        if (projection.toString().encodeToByteArray().size > limits.projectionBytes) throw ProjectionRejected()
        projection
    } catch (_: Exception) {
        // Projection exceptions may carry private values; expose only the typed rejection.
        throw ProjectionRejected()
    }

/**
 * ReplayComparison owns which fields differ. Only recognize its exact diagnostic prefixes;
 * never expose diagnostic values or guess from a redacted projection. A future unknown
 * diagnostic remains an explicit unclassified difference until the mapping is reviewed.
 */
private val comparisonFields =
    mapOf(
        "outcome" to ReplayDifferenceKind.Outcome,
        "ignore reason" to ReplayDifferenceKind.IgnoreReason,
        "failure" to ReplayDifferenceKind.FailureType,
        "revision" to ReplayDifferenceKind.Revision,
        "configuration" to ReplayDifferenceKind.Configuration,
        "context" to ReplayDifferenceKind.Context,
        "activations" to ReplayDifferenceKind.Activations,
        "registered commands" to ReplayDifferenceKind.RegisteredCommands,
        "scheduled timers" to ReplayDifferenceKind.ScheduledTimers,
        "counters" to ReplayDifferenceKind.Counters,
        "transitions" to ReplayDifferenceKind.Transitions,
        "exited" to ReplayDifferenceKind.Exited,
        "entered" to ReplayDifferenceKind.Entered,
        "commands" to ReplayDifferenceKind.CommandIntent,
        "cancelled scopes" to ReplayDifferenceKind.CancelledScopes,
        "timers scheduled" to ReplayDifferenceKind.TimerScheduledIntent,
        "timers cancelled" to ReplayDifferenceKind.TimerCancelledIntent,
        "effects" to ReplayDifferenceKind.EffectIntent,
    )

private fun differenceKind(diagnostic: String): ReplayDifferenceKind {
    if (diagnostic.startsWith("timer ")) return ReplayDifferenceKind.TimerDeadline
    val field = diagnostic.substringBefore(':')
    return if (field in comparisonFields) comparisonFields.getValue(field) else ReplayDifferenceKind.Unclassified
}

private fun RecordedStep<*, *, *, *>.outcomeView(): RecordedOutcomeView =
    when (this) {
        is RecordedStep.Committed -> RecordedOutcomeView.Handled
        is RecordedStep.Ignored -> if (reason == IgnoreReason.StaleCommand) RecordedOutcomeView.IgnoredStale else RecordedOutcomeView.Ignored
        is RecordedStep.Failed -> RecordedOutcomeView.Failed
    }

private fun DecisionOutcome.outcomeView(): RecordedOutcomeView =
    when (this) {
        DecisionOutcome.Handled -> RecordedOutcomeView.Handled
        is DecisionOutcome.Ignored -> if (reason == IgnoreReason.StaleCommand) RecordedOutcomeView.IgnoredStale else RecordedOutcomeView.Ignored
        is DecisionOutcome.Failed -> RecordedOutcomeView.Failed
    }

private fun inputKind(input: MachineInput<*>): String =
    when (input) {
        is MachineInput.Start -> "start"
        is MachineInput.Dispatch -> "dispatch"
        is MachineInput.BridgeReceived -> "bridge_received"
        is MachineInput.External -> "external"
        is MachineInput.TimerFired -> "timer_fired"
        is MachineInput.CommandResult -> "command_result"
        is MachineInput.CommandCompleted -> "command_completed"
        is MachineInput.CommandFailed -> "command_failed"
        is MachineInput.CommandAbandoned -> "command_abandoned"
        is MachineInput.EntryResult -> "entry_result"
    }

/**
 * Explicit developer registry. A transport adapter receives only a report, never a path,
 * codec, executable definition, or raw artifact. The path is selected locally by the owner.
 */
class DeveloperReplayRegistry(
    typed: List<RegisteredTypedReplay>,
    history: List<RegisteredHistoryView>,
    private val limits: ReplayAdmissionLimits = ReplayAdmissionLimits(),
) {
    private val definitions = typed.associateBy { it.key }
    private val schemas = history.associateBy { it.schema }

    init {
        require(definitions.size == typed.size && schemas.size == history.size)
    }

    fun inspectSelected(file: Path): DeveloperReplayAdmission {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return DeveloperReplayAdmission.Rejected(ReplayRejection.NotRegularFile)
        val bytes: ByteArray =
            try {
                val stream: InputStream = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)
                stream.use { input: InputStream ->
                    val read: ByteArray = input.readNBytes(limits.bytes + 1)
                    read
                }
            } catch (_: Exception) {
                // Do not export file paths or OS exception details from the selected artifact.
                return DeveloperReplayAdmission.Rejected(ReplayRejection.Unreadable)
            }
        if (bytes.size > limits.bytes) return DeveloperReplayAdmission.Rejected(ReplayRejection.TooLarge)
        return inspectBytes(bytes)
    }

    private fun inspectBytes(bytes: ByteArray): DeveloperReplayAdmission {
        return try {
            val text = bytes.decodeToString(throwOnInvalidSequence = true)
            if (!withinDepth(text, limits.depth)) return DeveloperReplayAdmission.Rejected(ReplayRejection.TooDeep)
            val header = Json.parseToJsonElement(text) as JsonObject
            when {
                "formatVersion" in header && "format" in header -> DeveloperReplayAdmission.Rejected(ReplayRejection.InvalidArtifact)
                "formatVersion" in header -> inspectTyped(header, text)
                "format" in header -> inspectHistory(header, bytes)
                else -> DeveloperReplayAdmission.Rejected(ReplayRejection.InvalidArtifact)
            }
        } catch (_: ProjectionRejected) {
            DeveloperReplayAdmission.Rejected(ReplayRejection.ProjectionRejected)
        } catch (_: Exception) {
            // Decoder diagnostics and exceptions may contain application data; never return them.
            DeveloperReplayAdmission.Rejected(ReplayRejection.InvalidArtifact)
        }
    }

    private fun inspectTyped(
        header: JsonObject,
        text: String,
    ): DeveloperReplayAdmission {
        if ((header.getValue("formatVersion") as JsonPrimitive).int != RECORDING_FORMAT_VERSION) return DeveloperReplayAdmission.Rejected(ReplayRejection.UnsupportedFormat)
        val key = ReplayDefinitionKey(header.string("definition"), header.string("version"))
        if (key !in definitions) return DeveloperReplayAdmission.Rejected(ReplayRejection.UnknownDefinitionVersion)
        if ((header.getValue("steps") as JsonArray).size > limits.entries) return DeveloperReplayAdmission.Rejected(ReplayRejection.TooManyEntries)
        return definitions.getValue(key).inspect(text, limits)
    }

    private fun inspectHistory(
        header: JsonObject,
        bytes: ByteArray,
    ): DeveloperReplayAdmission {
        if ((header.getValue("format") as JsonPrimitive).int != 1) return DeveloperReplayAdmission.Rejected(ReplayRejection.UnsupportedFormat)
        val schema = header.string("schema")
        if (schema !in schemas) return DeveloperReplayAdmission.Rejected(ReplayRejection.UnknownHistorySchema)
        if ((header.getValue("entries") as JsonArray).size > limits.entries) return DeveloperReplayAdmission.Rejected(ReplayRejection.TooManyEntries)
        return schemas.getValue(schema).inspect(bytes, limits)
    }
}

private fun JsonObject.string(key: String): String {
    val value = getValue(key) as JsonPrimitive
    require(value.isString)
    return value.content
}

/** Limit work before invoking JSON/typed codecs; syntax and canonical validation remain their job. */
private fun withinDepth(
    text: String,
    limit: Int,
): Boolean {
    var depth = 0
    var quoted = false
    var escaped = false
    for (char in text) {
        if (escaped) {
            escaped = false
            continue
        }
        when {
            quoted && char == '\\' -> escaped = true
            char == '"' -> quoted = !quoted
            quoted -> Unit
            char == '{' || char == '[' -> depth++
            char == '}' || char == ']' -> depth--
        }
        if (depth > limit) return false
    }
    return true
}
