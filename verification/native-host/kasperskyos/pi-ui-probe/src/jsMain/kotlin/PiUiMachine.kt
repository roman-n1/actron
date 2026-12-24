import actron.core.Action
import actron.statechart.machine.DecisionOutcome
import actron.statechart.machine.DefinitionId
import actron.statechart.machine.DefinitionVersion
import actron.statechart.machine.MachineInput
import actron.statechart.machine.MachineTime
import actron.statechart.machine.screenMachine

private sealed interface Phase {
    data object Idle : Phase

    data object Loading : Phase

    data object Done : Phase
}

private sealed interface Input : Action {
    data object Begin : Input

    data object Finish : Input

    data object Reset : Input
}

// Verification-only native UI boundary. Only the machine owns the current state.
@OptIn(ExperimentalJsExport::class)
@JsExport
class ActronPiUiSession {
    private val machine =
        screenMachine<Phase, Input, Nothing>(DefinitionId("kasperskyos-pi-ui"), DefinitionVersion("1"), Phase.Idle) {
            state<Phase.Idle> { on<Input.Begin> { target { Phase.Loading } } }
            state<Phase.Loading> {
                on<Input.Finish> { target { Phase.Done } }
                on<Input.Reset> { target { Phase.Idle } }
            }
            state<Phase.Done> { on<Input.Reset> { target { Phase.Idle } } }
        }
    private var snapshot = machine.decide(machine.initialSnapshot(Phase.Idle), MachineInput.Start(MachineTime.Zero)).snapshot

    // Stable concrete codes for this fixture's C adapter, not a public Actron ABI.
    fun phase(): Int =
        when (snapshot.context) {
            Phase.Idle -> 0
            Phase.Loading -> 1
            Phase.Done -> 2
        }

    fun begin(): Int = dispatch(Input.Begin)

    fun finish(): Int = dispatch(Input.Finish)

    fun reset(): Int = dispatch(Input.Reset)

    private fun dispatch(input: Input): Int {
        val decision = machine.decide(snapshot, MachineInput.Dispatch(input, MachineTime.Zero))
        if (decision.outcome is DecisionOutcome.Ignored) {
            check(decision.snapshot == snapshot)
        }
        snapshot = decision.snapshot
        return phase()
    }
}

// Fixed JS bridge entry point for QuickJS; each native screen owns its session.
fun main() {
    js("globalThis").actronPiUiCreate = { ActronPiUiSession() }
}
