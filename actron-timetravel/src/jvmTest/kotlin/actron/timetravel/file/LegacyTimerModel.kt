package actron.timetravel.file

import actron.core.Action
import actron.core.Event
import actron.observability.StoreInstanceId
import actron.statechart.machine.DefinitionId
import actron.statechart.machine.DefinitionVersion
import actron.statechart.machine.typedStateMachine
import actron.timetravel.RecordingCodec
import kotlinx.serialization.Serializable
import kotlin.time.Duration.Companion.milliseconds

internal object LegacyTimerModel {
    @Serializable
    sealed interface State {
        @Serializable
        data object Waiting : State

        @Serializable
        data object Completed : State
    }

    @Serializable
    sealed interface Input : Action

    @Serializable
    sealed interface Output : Event

    @Serializable
    data object NoCommand

    val initial = State.Waiting
    val store = StoreInstanceId("legacy-timer")
    val name = RecordingFileFormat.segmentName(store, 1)
    val delay = 350.milliseconds
    val machine =
        typedStateMachine<State, Input, NoCommand, Output>(
            DefinitionId("legacy-timer"),
            DefinitionVersion("1"),
            initial,
        ) {
            state<State.Waiting> {
                after(delay) { target { State.Completed } }
            }
            state<State.Completed> {}
        }
    val codec = RecordingCodec(State.serializer(), Input.serializer(), NoCommand.serializer(), Output.serializer())
}
