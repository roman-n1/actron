package actron.developer.inspector

import actron.core.Action
import actron.core.InputAttribution
import actron.statechart.StateId
import actron.statechart.machine.Decision
import actron.statechart.machine.DecisionObserver
import actron.statechart.machine.DefinitionId
import actron.statechart.machine.DefinitionVersion
import actron.statechart.machine.MachineInput
import actron.statechart.machine.MachineStore
import actron.statechart.machine.ScreenMachine
import actron.statechart.machine.screenMachine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeout

internal sealed interface ConsumerState {
    val privateLabel: String

    data class Off(
        override val privateLabel: String,
    ) : ConsumerState

    data class On(
        override val privateLabel: String,
    ) : ConsumerState
}

internal sealed interface ConsumerAction : Action {
    data object Toggle : ConsumerAction
}

internal fun consumerDefinition(): ScreenMachine<ConsumerState, ConsumerAction, Nothing> =
    screenMachine(DefinitionId("consumer-switch"), DefinitionVersion("1"), ConsumerState.Off("initial")) {
        state<ConsumerState.Off>(StateId("Off")) {
            on<ConsumerAction.Toggle> { target { ConsumerState.On(state.privateLabel) } }
        }
        state<ConsumerState.On>(StateId("On")) {
            on<ConsumerAction.Toggle> { target { ConsumerState.Off(state.privateLabel) } }
        }
    }

/** The composition root registers both concrete instances, with immutable declaration vocabulary. */
internal class ConsumerMachine(
    machine: ScreenMachine<ConsumerState, ConsumerAction, Nothing>,
    instance: String,
    privateLabel: String,
    scope: CoroutineScope,
) {
    private val capture = ConsumerCapture()
    val definition =
        InspectorMetadataDefinition(
            instance,
            machine.id.value,
            machine.version.value,
            machine.chart.states
                .map { it.id.value }
                .toSet(),
            machine.chart.transitions.size,
        )
    val store = MachineStore(machine, ConsumerState.Off(privateLabel), scope, observers = listOf(capture))

    suspend fun start() {
        store.start()
        capture.awaitCommit()
    }

    suspend fun toggle() {
        store.dispatch(ConsumerAction.Toggle)
        capture.awaitCommit()
    }

    // Owner commands are sequential in this app; start/dispatch have awaited commitment before grant.
    fun grant(): OwnerApprovedMetadataAttachment =
        capture.grant(
            definition,
            store.state.value.configuration.active
                .map { it.value },
        )
}

/** Holds one bounded structural observation only during the approved lifetime; never reads the context. */
private class ConsumerCapture : DecisionObserver<ConsumerState, ConsumerAction, Unit, Nothing> {
    private sealed interface Capture {
        data object Disabled : Capture

        data class Active(
            val ordinal: Long,
            val pending: InspectorMetadataPoll,
        ) : Capture
    }

    private var capture: Capture = Capture.Disabled
    private val commits = Channel<Unit>(1)

    // This witness's local owner issues one command at a time; it does not wait on the MCP reader.
    suspend fun awaitCommit() = withTimeout(5_000) { commits.receive() }

    @Synchronized
    fun grant(
        definition: InspectorMetadataDefinition,
        active: List<String>,
    ): OwnerApprovedMetadataAttachment {
        check(capture == Capture.Disabled)
        capture = Capture.Active(1, InspectorMetadataPoll.Ready(InspectorMetadataFrame(1, active, emptyList())))
        return OwnerApprovedMetadataAttachment(definition, poll = ::poll, release = ::release)
    }

    @Synchronized
    override fun onCommitted(
        input: InputAttribution,
        machineInput: MachineInput<ConsumerAction>,
        decision: Decision<ConsumerState, Unit, Nothing>,
    ) {
        val current = capture
        if (current is Capture.Active) {
            val ordinal = current.ordinal + 1
            val frame =
                InspectorMetadataFrame(
                    ordinal,
                    decision.snapshot.configuration.active
                        .map { it.value },
                    decision.transitions
                        .map { it.index }
                        .distinct()
                        .sorted(),
                )
            capture = Capture.Active(ordinal, InspectorMetadataPoll.Ready(frame))
        }
        check(commits.trySend(Unit).isSuccess)
    }

    @Synchronized
    private fun poll(): InspectorMetadataPoll =
        when (val current = capture) {
            Capture.Disabled -> {
                InspectorMetadataPoll.Closed
            }

            is Capture.Active -> {
                capture = Capture.Active(current.ordinal, InspectorMetadataPoll.Drained(current.ordinal))
                current.pending
            }
        }

    @Synchronized
    private fun release() {
        capture = Capture.Disabled
    }
}
