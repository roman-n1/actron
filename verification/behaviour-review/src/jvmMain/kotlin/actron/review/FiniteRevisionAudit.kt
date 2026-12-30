package actron.review

import actron.core.Action
import actron.core.Event
import actron.statechart.ActionMatcher
import actron.statechart.AtomicState
import actron.statechart.EffectKey
import actron.statechart.GuardKey
import actron.statechart.StateChartDefinition
import actron.statechart.StateId
import actron.statechart.Transition
import actron.statechart.machine.DefinitionId
import actron.statechart.machine.DefinitionVersion
import actron.statechart.machine.Machine
import actron.statechart.machine.MachineInput
import actron.statechart.machine.MachineTime
import actron.statechart.test.FiniteModelState
import actron.statechart.test.FiniteModelTransition
import actron.statechart.test.auditFiniteModel
import kotlin.time.Duration.Companion.milliseconds

/** An application-owned, effect-free, closed finite alphabet, not an arbitrary Kotlin parser. */
internal object FiniteRevisionAudit {
    private data class Begin(
        val revision: Int,
    ) : Action

    private data class Found(
        val revision: Int,
    ) : Action

    private val idle = StateId("idle")
    private val loading = StateId("loading")
    private val done = StateId("done")
    private val machine =
        Machine<Int, Action, Nothing, Event>(
            DefinitionId("finite-revision-contract"),
            DefinitionVersion("1"),
            StateChartDefinition(
                idle,
                listOf(AtomicState(idle), AtomicState(loading), AtomicState(done)),
                listOf(
                    Transition(idle, loading, ActionMatcher.of<Begin>("begin"), effect = EffectKey("revision")),
                    Transition(loading, done, ActionMatcher.of<Found>("found"), guard = GuardKey("same-revision")),
                ),
            ),
        ) {
            effect("revision") { _, action -> (action as Begin).revision }
            guard("same-revision") { snapshot, action -> snapshot.context == (action as Found).revision }
        }

    fun report(): FiniteAuditReport {
        val now = MachineTime.Zero + 350.milliseconds
        val initial = machine.decide(machine.initialSnapshot(0), MachineInput.Start(MachineTime.Zero)).snapshot
        val one = machine.decide(initial, MachineInput.Dispatch(Begin(1), now)).snapshot
        val two = machine.decide(initial, MachineInput.Dispatch(Begin(2), now)).snapshot
        // The done snapshots are reachable only for their own matching revision.
        val doneOne = machine.decide(one, MachineInput.Dispatch(Found(1), now)).snapshot
        val doneTwo = machine.decide(two, MachineInput.Dispatch(Found(2), now)).snapshot
        val outside = machine.decide(machine.initialSnapshot(3), MachineInput.Start(MachineTime.Zero)).snapshot
        val snapshots = linkedMapOf("idle" to initial, "loading1" to one, "loading2" to two, "done1" to doneOne, "done2" to doneTwo, "outside-entry" to outside)
        val labels = snapshots.entries.associate { (name, snapshot) -> snapshot to name }
        check(labels.size == snapshots.size)
        val alphabet = linkedMapOf<String, Action>("Begin(1)" to Begin(1), "Begin(2)" to Begin(2), "Found(1)" to Found(1), "Found(2)" to Found(2))
        val states = snapshots.map { (name, snapshot) -> FiniteModelState(name, snapshot.configuration) }
        val transitions =
            snapshots.flatMap { (source, snapshot) ->
                alphabet.map { (label, action) ->
                    val decision = machine.decide(snapshot, MachineInput.Dispatch(action, now))
                    // No live work or effects may be suppressed by this declaration of the observation contract.
                    check(decision.commands.isEmpty() && decision.effects.isEmpty() && decision.timersScheduled.isEmpty())
                    FiniteModelTransition(source, label, labels.getValue(decision.snapshot), decision.outcome)
                }
            }
        return FiniteAuditReport(machine.id.value, alphabet.keys.toList(), auditFiniteModel(states, alphabet.keys.toList(), listOf("idle"), transitions))
    }
}
