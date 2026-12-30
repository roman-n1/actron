package actron.developer.inspector

import actron.core.Action
import actron.statechart.StateId
import actron.statechart.machine.DefinitionId
import actron.statechart.machine.DefinitionVersion
import actron.statechart.machine.ScreenMachine
import actron.statechart.machine.screenMachine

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
