package consumer

import actron.core.ExceptionHandler
import actron.statechart.StateId
import actron.statechart.machine.AdmissionPolicy
import actron.statechart.machine.CommandHandler
import actron.statechart.machine.DefinitionId
import actron.statechart.machine.DefinitionVersion
import actron.statechart.machine.Machine
import actron.statechart.machine.MachineStore
import actron.statechart.machine.ScreenMachine
import actron.statechart.machine.screenMachine
import actron.statechart.machine.typedStateMachine
import kotlinx.coroutines.CoroutineScope
import kotlin.time.Duration.Companion.seconds

fun configuredMachine(scope: CoroutineScope) =
    MachineStore(
        machine,
        Counter(),
        CommandHandler { _, _ -> },
        scope,
        coroutineContext = scope.coroutineContext,
        admission = AdmissionPolicy.Bounded(32),
    ) {
        exceptionHandler(ExceptionHandler.Ignore)
    }

fun screenWithDirectEntry(load: suspend () -> Unit): ScreenMachine<Counter, Increment, Ev> =
    screenMachine(DefinitionId("screen-consumer"), DefinitionVersion("1"), Counter()) {
        state<Counter> {
            onEnter {
                load()
                event(Ev)
            }
        }
    }

sealed interface ContractState {
    val query: String

    data class Loading(
        override val query: String,
        val attempt: Int,
    ) : ContractState

    data class Ready(
        override val query: String,
        val items: List<String>,
    ) : ContractState

    data class Active(
        override val query: String,
    ) : ContractState
}

sealed interface ContractAction : actron.core.Action {
    data class Result(
        val items: List<String>,
    ) : ContractAction

    data object ReportLocally : ContractAction

    data object ReportGlobally : ContractAction
}

data class ContractEvent(
    val text: String,
) : actron.core.Event

fun screenScopes(): ScreenMachine<ContractState, ContractAction, ContractEvent> =
    screenMachine(DefinitionId("screen-scopes"), DefinitionVersion("1"), ContractState.Loading("Oslo", 1)) {
        onEvent<ContractAction.ReportGlobally> { state: ContractState, _ -> ContractEvent(state.query) }
        state<ContractState.Loading> {
            onEnter {
                event(ContractEvent(state.attempt.toString()))
                dispatch(ContractAction.ReportLocally)
            }
            on<ContractAction.Result> {
                guard { state.attempt > 0 }
                target {
                    val loading: ContractState.Loading = state
                    ContractState.Ready(loading.query, it.items)
                }
            }
            always {
                guard { state.attempt == 0 }
                target { ContractState.Ready(state.query, emptyList()) }
            }
            after(1.seconds) {
                target { ContractState.Loading(state.query, state.attempt + 1) }
            }
            onEvent<ContractAction.ReportLocally> { state: ContractState.Loading, _ ->
                ContractEvent(state.attempt.toString())
            }
        }
        state<ContractState.Ready>()
    }

fun hierarchicalScopes(): Machine<ContractState, ContractAction, Unit, ContractEvent> =
    typedStateMachine(DefinitionId("hierarchy-scopes"), DefinitionVersion("1"), ContractState.Active("Oslo")) {
        compound<ContractState.Active>(initial = ContractState.Loading("Oslo", 1)) {
            state<ContractState.Loading>(enter = { context: ContractState -> ContractState.Loading(context.query, 1) }) {
                transition<ContractAction.Result, ContractState.Ready> { context: ContractState, _ -> context.query.isNotEmpty() }
            }
            state<ContractState.Ready>(enter = { context: ContractState -> ContractState.Ready(context.query, emptyList()) })
        }
    }

fun directScreen(scope: CoroutineScope) =
    MachineStore<Counter, Increment, Ev>(
        id = DefinitionId("direct-consumer"),
        version = DefinitionVersion("1"),
        initial = Counter(),
        scope = scope,
    ) {
        state<Counter> {
            on<Increment> { target { state.copy(count = state.count + 1) } }
        }
    }

fun explicitNodes(): Machine<Counter, Increment, Unit, Ev> =
    typedStateMachine(
        id = DefinitionId("explicit-nodes"),
        version = DefinitionVersion("1"),
        initialId = StateId("Idle"),
    ) {
        state(StateId("Idle")) {}
    }

// A StateId may itself be application data. Named initial must still select the typed form.
fun stateIdAsData(): Machine<StateId, Increment, Unit, Ev> =
    typedStateMachine(
        id = DefinitionId("typed-state-id"),
        version = DefinitionVersion("1"),
        initial = StateId("data"),
    ) {
        state<StateId>()
    }

data class CounterRegions(
    val left: Counter = Counter(),
    val right: Counter = Counter(),
)

fun rootRegions(): Machine<CounterRegions, Increment, Unit, Ev> =
    typedStateMachine(DefinitionId("root-regions"), DefinitionVersion("1")) {
        region("Left", Counter(), { it.left }, { context, state -> context.copy(left = state) }) {
            state<Counter>()
        }
        region("Right", Counter(), { it.right }, { context, state -> context.copy(right = state) }) {
            state<Counter>()
        }
    }
