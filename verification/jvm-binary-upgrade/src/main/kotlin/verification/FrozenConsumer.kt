package verification

import actron.core.Action
import actron.core.Event
import actron.statechart.machine.DefinitionId
import actron.statechart.machine.DefinitionVersion
import actron.statechart.machine.Machine
import actron.statechart.machine.MachineInput
import actron.statechart.machine.MachineTime
import actron.statechart.machine.typedStateMachine
import java.io.File

private data class Counter(
    val value: Int = 0,
)

private data object Increment : Action

private data object Ignored : Action

fun main(args: Array<String>) {
    check(args.size == 2 && Runtime.version().feature() == 11)
    val domain = checkNotNull(Machine::class.java.protectionDomain)
    val source = checkNotNull(domain.codeSource)
    val jar = checkNotNull(source.location)
    check(File(jar.toURI()).canonicalPath == args[0])
    val definition =
        typedStateMachine<Counter, Action, Nothing, Event>(
            DefinitionId("frozen-counter"),
            DefinitionVersion("1"),
            Counter(),
        ) {
            state<Counter> {
                on<Increment> { target { state.copy(value = state.value + 1) } }
            }
        }
    val start = definition.decide(definition.initialSnapshot(Counter()), MachineInput.Start(MachineTime.Zero)).snapshot
    val advanced = definition.decide(start, MachineInput.Dispatch(Increment, MachineTime.Zero)).snapshot
    val ignored = definition.decide(advanced, MachineInput.Dispatch(Ignored, MachineTime.Zero)).snapshot
    check(start.context.value == 0 && advanced.context.value == 1 && ignored.context.value == 1)
    println("Frozen JVM consumer passed on Java 11 (consumer sha256=${args[1]}, counter=0/1/1)")
}
