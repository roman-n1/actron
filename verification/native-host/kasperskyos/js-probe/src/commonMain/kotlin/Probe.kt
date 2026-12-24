import actron.core.Action
import actron.core.Event
import actron.statechart.machine.DecisionOutcome
import actron.statechart.machine.DefinitionId
import actron.statechart.machine.DefinitionVersion
import actron.statechart.machine.MachineInput
import actron.statechart.machine.MachineTime
import actron.statechart.machine.screenMachine

sealed interface Phase {
    data object Idle : Phase

    data object Loading : Phase

    data object Done : Phase
}

sealed interface Input : Action {
    data object Begin : Input

    data object Finish : Input

    data object Report : Input
}

internal data object Finished : Event

fun main() {
    val machine =
        screenMachine<Phase, Input, Finished>(DefinitionId("kasperskyos-js-probe"), DefinitionVersion("1"), Phase.Idle) {
            onEvent<Input.Report> { _, _ -> Finished }
            state<Phase.Idle> { on<Input.Begin> { target { Phase.Loading } } }
            state<Phase.Loading> { on<Input.Finish> { target { Phase.Done } } }
            state<Phase.Done>()
        }
    repeat(2) { run ->
        var snapshot = machine.decide(machine.initialSnapshot(Phase.Idle), MachineInput.Start(MachineTime.Zero)).snapshot
        check(snapshot.context == Phase.Idle)
        // Negative control: Finish cannot skip Loading.
        val ignored = machine.decide(snapshot, MachineInput.Dispatch(Input.Finish, MachineTime.Zero))
        check(ignored.outcome is DecisionOutcome.Ignored)
        check(ignored.snapshot == snapshot)
        check(ignored.effects.isEmpty())
        snapshot = machine.decide(snapshot, MachineInput.Dispatch(Input.Begin, MachineTime.Zero)).snapshot
        check(snapshot.context == Phase.Loading)
        snapshot = machine.decide(snapshot, MachineInput.Dispatch(Input.Finish, MachineTime.Zero)).snapshot
        check(snapshot.context == Phase.Done)
        val reported = machine.decide(snapshot, MachineInput.Dispatch(Input.Report, MachineTime.Zero))
        check(reported.snapshot.context == Phase.Done)
        check(reported.effects.single().event == Finished)
        println("ACTRON KOS JS RUN ${run + 1} Idle -> Loading -> Done; invalid Finish ignored; Finished observed")
    }
    launchAsyncProbe()
}
