package actron.example.weather.app.debug

import actron.core.Action
import actron.core.InputAttribution
import actron.developer.inspector.InspectorMetadataDefinition
import actron.developer.inspector.InspectorMetadataFrame
import actron.developer.inspector.InspectorMetadataPoll
import actron.developer.inspector.OwnerApprovedMetadataAttachment
import actron.statechart.StateId
import actron.statechart.machine.Decision
import actron.statechart.machine.DecisionObserver
import actron.statechart.machine.DefinitionId
import actron.statechart.machine.DefinitionVersion
import actron.statechart.machine.MachineInput
import actron.statechart.machine.ScreenMachine
import actron.statechart.machine.screenMachine

internal sealed interface MetadataSwitchState {
    data object Off : MetadataSwitchState

    data object On : MetadataSwitchState
}

internal sealed interface MetadataSwitchAction : Action {
    data object Toggle : MetadataSwitchAction
}

internal fun metadataSwitchMachine(): ScreenMachine<MetadataSwitchState, MetadataSwitchAction, Nothing> =
    screenMachine(DefinitionId("switch"), DefinitionVersion("1"), MetadataSwitchState.Off) {
        state<MetadataSwitchState.Off>(StateId("Off")) {
            on<MetadataSwitchAction.Toggle> { target { MetadataSwitchState.On } }
        }
        state<MetadataSwitchState.On>(StateId("On")) {
            on<MetadataSwitchAction.Toggle> { target { MetadataSwitchState.Off } }
        }
    }

internal fun metadataSwitchDefinition(
    machine: ScreenMachine<MetadataSwitchState, MetadataSwitchAction, Nothing>,
    instance: String,
): InspectorMetadataDefinition =
    InspectorMetadataDefinition(
        instance,
        machine.id.value,
        machine.version.value,
        machine.chart.states
            .map { it.id.value }
            .toSet(),
        machine.chart.transitions.size,
    )

/** Fixture-only latest observation; synchronization crosses the Store and private bridge workers. */
internal class MetadataSwitchCapture : DecisionObserver<MetadataSwitchState, MetadataSwitchAction, Unit, Nothing> {
    private var ordinal = 0L
    private var pending: InspectorMetadataPoll = InspectorMetadataPoll.Drained(0)
    private var releases = 0
    val released: Int
        @Synchronized get() = releases

    @Synchronized
    override fun onCommitted(
        input: InputAttribution,
        machineInput: MachineInput<MetadataSwitchAction>,
        decision: Decision<MetadataSwitchState, Unit, Nothing>,
    ) {
        ordinal++
        pending =
            InspectorMetadataPoll.Ready(
                InspectorMetadataFrame(
                    ordinal,
                    decision.snapshot.configuration.active
                        .map { it.value },
                    decision.transitions
                        .map { it.index }
                        .distinct()
                        .sorted(),
                ),
            )
    }

    @Synchronized
    private fun poll(): InspectorMetadataPoll {
        val current = pending
        pending = InspectorMetadataPoll.Drained(ordinal)
        return current
    }

    @Synchronized
    private fun release() {
        releases++
    }

    fun approved(definition: InspectorMetadataDefinition) = OwnerApprovedMetadataAttachment(definition, poll = ::poll, release = ::release)
}
