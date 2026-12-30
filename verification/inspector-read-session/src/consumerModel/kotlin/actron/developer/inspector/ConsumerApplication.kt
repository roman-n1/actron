package actron.developer.inspector

import actron.core.Action
import actron.core.Event
import actron.statechart.ActionMatcher
import actron.statechart.AtomicState
import actron.statechart.StateChartDefinition
import actron.statechart.StateId
import actron.statechart.Transition
import actron.statechart.machine.CommandHandler
import actron.statechart.machine.DecisionObserver
import actron.statechart.machine.DefinitionId
import actron.statechart.machine.DefinitionVersion
import actron.statechart.machine.Machine
import actron.statechart.machine.MachineStore
import actron.statechart.machine.ScreenMachine
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope

internal typealias ConsumerSwitchStore = MachineStore<ConsumerState, ConsumerAction, Unit, Nothing>
internal typealias ConsumerWorkStore = MachineStore<String, ConsumerWorkAction, String, Event>

/** Actual app Store factories shared by ordinary and opt-in debug composition roots. */
internal fun createConsumerSwitchStore(
    definition: ScreenMachine<ConsumerState, ConsumerAction, Nothing>,
    label: String,
    scope: CoroutineScope,
    observers: List<DecisionObserver<ConsumerState, ConsumerAction, Unit, Nothing>> = emptyList(),
): ConsumerSwitchStore = MachineStore(definition, ConsumerState.Off(label), scope, observers = observers)

internal sealed interface ConsumerWorkAction : Action {
    data object Load : ConsumerWorkAction

    data object Done : ConsumerWorkAction
}

/** The application—not Inspector—owns this synthetic delayed repository operation. */
internal class ConsumerWorkControl {
    private val invoked = CompletableDeferred<Unit>()
    private val completed = CompletableDeferred<Unit>()

    val handler =
        CommandHandler<String, ConsumerWorkAction> { envelope, results ->
            check(envelope.command == "PRIVATE-WORK-COMMAND")
            check(invoked.complete(Unit))
            completed.await()
            results.result(ConsumerWorkAction.Done)
        }

    suspend fun awaitCommandStarted() = invoked.await()

    fun finish() {
        completed.complete(Unit)
    }
}

internal fun consumerWorkDefinition(): Machine<String, ConsumerWorkAction, String, Event> {
    val idle = StateId("Idle")
    val loading = StateId("Loading")
    val done = StateId("Done")
    val chart =
        StateChartDefinition(
            idle,
            listOf(AtomicState(idle), AtomicState(loading), AtomicState(done)),
            listOf(
                Transition(idle, loading, ActionMatcher.of<ConsumerWorkAction.Load>("load")),
                Transition(loading, done, ActionMatcher.of<ConsumerWorkAction.Done>("done")),
            ),
        )
    return Machine(DefinitionId("consumer-work"), DefinitionVersion("1"), chart) {
        onEnter(loading) { command("PRIVATE-WORK-COMMAND") }
    }
}

internal fun createConsumerWorkStore(
    definition: Machine<String, ConsumerWorkAction, String, Event>,
    control: ConsumerWorkControl,
    scope: CoroutineScope,
    observers: List<DecisionObserver<String, ConsumerWorkAction, String, Event>> = emptyList(),
): ConsumerWorkStore = MachineStore(definition, "PRIVATE-WORK-CONTEXT", control.handler, scope, observers = observers)
