package actron.statechart.machine

import actron.core.Event
import actron.statechart.StateId

internal enum class DecisionStepKind { Input, Automatic }

/** A speculative engine step, not a Store commit or a replay input. */
internal data class DecisionStep(
    val kind: DecisionStepKind,
    val before: Set<StateId>,
    val after: Set<StateId>,
    val transitions: List<TransitionId>,
    val guards: List<GuardEvaluation>,
)

/** The decision alone describes whether the macrostep succeeded or was rolled back. */
internal data class ObservedMicrosteps<C : Any, CMD : Any, E : Event>(
    val decision: Decision<C, CMD, E>,
    val steps: List<DecisionStep>,
    // Guards can run in a finishing round or in a round that fails before execution.
    val trailingGuards: List<GuardEvaluation>,
)

internal class MicrostepTrace(
    private val selection: SelectionTrace = SelectionTrace(),
) : SelectionObservation by selection {
    override val recordsSteps: Boolean = true
    private val steps = mutableListOf<DecisionStep>()
    private var guardOffset = 0

    override fun recordStep(
        kind: DecisionStepKind,
        before: Set<StateId>,
        after: Set<StateId>,
        transitions: List<TransitionId>,
    ) {
        steps += DecisionStep(kind, before.toSet(), after.toSet(), transitions.toList(), selection.guards.drop(guardOffset))
        guardOffset = selection.guards.size
    }

    fun <C : Any, CMD : Any, E : Event> finish(decision: Decision<C, CMD, E>): ObservedMicrosteps<C, CMD, E> = ObservedMicrosteps(decision, steps.toList(), selection.guards.drop(guardOffset))
}
