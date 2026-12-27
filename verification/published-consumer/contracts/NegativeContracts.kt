package consumer

import Found
import SearchState
import actron.core.ExceptionHandler
import actron.statechart.machine.CommandHandler
import actron.statechart.machine.DefinitionId
import actron.statechart.machine.DefinitionVersion
import actron.statechart.machine.MachineSnapshot
import actron.statechart.machine.MachineStore
import actron.statechart.machine.typedStateMachine
import kotlinx.coroutines.CoroutineScope
import kotlin.time.Duration.Companion.seconds

// Each forbidden operation has its own expected compiler diagnostic. One unrelated error must
// never make this test pass; the verifier requires a diagnostic for every labelled line.
fun forbiddenMachineConfiguration(scope: CoroutineScope) =
    MachineStore(machine, Counter(), CommandHandler { _, _ -> }, scope) {
        state<MachineSnapshot<Counter>> {} // reject: state
        initialState(TODO()) // reject: initialState
        recover<IllegalStateException> {} // reject: recover
    }

fun forbiddenHandwrittenStore(scope: CoroutineScope) = actron.core.Store<MachineSnapshot<Counter>, Increment, Ev>(machine.initialSnapshot(Counter()), scope.coroutineContext) {} // reject: Store

fun forbiddenCoroutineChart(scope: CoroutineScope) = actron.statechart.StateChartStore<Counter, Increment, Ev>(machine.chart, Counter(), scope.coroutineContext) {} // reject: StateChartStore

fun forbiddenRuntimeBypass(scope: CoroutineScope) = actron.core.createRuntimeStore<MachineSnapshot<Counter>, Increment, Ev>(machine.initialSnapshot(Counter()), scope.coroutineContext) {} // reject: internal API

// Both forbidden binding arguments must be rejected; overload resolution also reports
// the call and its untyped lambda when no typedStateMachine candidate accepts them.
fun forbiddenRootBinding() =
    typedStateMachine<Counter, Increment, SampleCommand, Ev>( // reject: None of the following candidates is applicable
        DefinitionId("root-binding"),
        DefinitionVersion("1"),
        Counter(),
        readState = { value: Counter -> value.count }, // reject: readState
        writeState = { value: Counter, count: Int -> value.copy(count = count) }, // reject: writeState
    ) { state<Counter>() } // reject: Unresolved reference 'state'

fun forbiddenRootWriters() =
    typedStateMachine<Counter, Increment, SampleCommand, Ev>(
        DefinitionId("root-writers"),
        DefinitionVersion("1"),
        Counter(),
    ) {
        state<Counter> {
            on<Increment> {
                target { state.copy(count = state.count + 1) }
                update { Counter() } // reject: update
            }
            onEnter { state = Counter() } // reject: reassigned
            onExit { context = Counter() } // reject: context
        }
    }

fun forbiddenScreenCommand() =
    actron.statechart.machine.screenMachine<Counter, Increment, Ev>(
        DefinitionId("direct-entry"),
        DefinitionVersion("1"),
        Counter(),
    ) {
        state<Counter> {
            onEnter { command(SampleCommand) } // reject: command
        }
    }

fun forbiddenSiblingScreenField() =
    actron.statechart.machine.screenMachine<SearchState, Found, Nothing>(
        DefinitionId("typed-screen-negative"),
        DefinitionVersion("1"),
        SearchState.Loading("Oslo"),
    ) {
        state<SearchState.Loading> {
            onEnter { dispatch(Found(state.query, state.items)) } // reject: Unresolved reference 'items'
        }
        state<SearchState.Ready>()
    }

data object ForeignAction : actron.core.Action

data object ForeignEvent : actron.core.Event

data object ForeignState

fun forbiddenScreenScopes() =
    actron.statechart.machine.screenMachine<ContractState, ContractAction, ContractEvent>(
        DefinitionId("screen-scopes-negative"),
        DefinitionVersion("1"),
        ContractState.Loading("Oslo", 1),
    ) {
        onEvent<ContractAction.ReportGlobally> { state, _ ->
            ContractEvent(state.attempt.toString()) // reject: Unresolved reference 'attempt'
        }
        state<ContractState.Loading> {
            onEnter {
                dispatch(ForeignAction) // reject: actual type is 'ForeignAction', but 'ContractAction' was expected
                event(ForeignEvent) // reject: actual type is 'ForeignEvent', but 'ContractEvent' was expected
            }
            on<ForeignAction> { reenter() } // reject: must be subtype of 'ContractAction', but actual: 'ForeignAction'
            on<ContractAction.Result> {
                guard { state.items.isEmpty() } // reject: Unresolved reference 'items'
                target { ContractState.Ready(state.query, state.items) } // reject: Unresolved reference 'items'
            }
            on<ContractAction.ReportLocally> {
                target { ForeignState } // reject: return type mismatch: expected 'ContractState', actual 'ForeignState'
            }
            always {
                target { ContractState.Ready(state.query, state.items) } // reject: Unresolved reference 'items'
            }
            after(1.seconds) {
                target { ContractState.Ready(state.query, state.items) } // reject: Unresolved reference 'items'
            }
            onEvent<ContractAction.ReportLocally> { state, _ ->
                ContractEvent(state.items.toString()) // reject: Unresolved reference 'items'
            }
            state<ContractState.Ready>() // reject: implicit receiver
        }
        state<ContractState.Ready>()
    }

// The previous construction entry points are no longer public source contracts.
fun forbiddenBehaviorDsl() = actron.statechart.machine.behaviorStateMachine<Counter, Increment, Unit, Ev>(DefinitionId("behavior"), DefinitionVersion("1"), Counter()) { state<Counter>() } // reject: behaviorStateMachine

fun forbiddenSeparateNodeDsl() = actron.statechart.machine.stateMachine<Counter, Increment, Unit, Ev>(DefinitionId("nodes"), DefinitionVersion("1"), actron.statechart.StateId("Idle")) { state(actron.statechart.StateId("Idle")) {} } // reject: stateMachine

fun forbiddenSeparateParallelDsl() = actron.statechart.machine.parallelStateMachine<Counter, Increment, Unit, Ev>(DefinitionId("regions"), DefinitionVersion("1")) {} // reject: parallelStateMachine
