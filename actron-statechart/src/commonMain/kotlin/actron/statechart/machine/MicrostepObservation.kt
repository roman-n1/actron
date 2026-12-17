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
    val explanation: DecisionExplanation,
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

    fun <C : Any, CMD : Any, E : Event> finish(
        decision: Decision<C, CMD, E>,
        active: Set<StateId>,
    ): ObservedMicrosteps<C, CMD, E> = ObservedMicrosteps(decision, selection.explanation(active, selection.selected), steps.toList(), selection.guards.drop(guardOffset))
}

internal interface DecisionMicrostepObserver {
    fun onMicrosteps(
        input: actron.core.InputAttribution,
        description: String,
    )
}

internal fun <C : Any, CMD : Any, E : Event> ObservedMicrosteps<C, CMD, E>.describeSteps(): String =
    buildString {
        val result =
            when (decision.outcome) {
                DecisionOutcome.Handled -> "handled"
                is DecisionOutcome.Ignored -> "ignored"
                is DecisionOutcome.Failed -> "rolled back"
            }
        append("Microsteps (decision: ").append(result).append(')')
        steps.forEachIndexed { index, step ->
            append('\n')
                .append(index + 1)
                .append(". ")
                .append(step.kind)
                .append(": ")
            append(
                step.before
                    .map { it.value }
                    .sorted()
                    .joinToString(),
            ).append(" → ")
            append(
                step.after
                    .map { it.value }
                    .sorted()
                    .joinToString(),
            )
            if (step.transitions.isNotEmpty()) append(" [transitions: ").append(step.transitions.joinToString()).append(']')
            step.guards.forEach {
                append('\n')
                    .append("   ")
                    .append(it.label)
                    .append(" = ")
                    .append(it.result)
            }
        }
        if (trailingGuards.isNotEmpty()) {
            append("\nGuards after the last completed step:")
            trailingGuards.forEach {
                append('\n')
                    .append("   ")
                    .append(it.label)
                    .append(" = ")
                    .append(it.result)
            }
        }
    }
