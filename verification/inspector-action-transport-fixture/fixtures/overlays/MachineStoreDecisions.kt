package actron.statechart.machine

import actron.core.Action
import actron.core.Event
import actron.core.InputAttribution

/** Computes one decision and selects its outcome under the core's processing lock. */
internal class MachineStoreDecisions<C : Any, A : Action, CMD : Any, E : Event>(
    private val machine: Machine<C, A, CMD, E>,
    private val observers: List<DecisionObserver<C, A, CMD, E>>,
    private val observe: ((DecisionObserver<C, A, CMD, E>) -> Unit) -> Unit,
    private val publication: MachineStorePublication<C, A, CMD, E>,
    private val recordDecision: (InputAttribution, DecisionOutcome) -> Unit,
) {
    fun decide(
        snapshot: MachineSnapshot<C>,
        input: MachineInput<A>,
        inputId: InputAttribution,
        commit: (MachineSnapshot<C>) -> Unit,
    ) {
        val decision = decideAndObserve(snapshot, input, inputId)
        recordDecision(inputId, decision.outcome)
        when (val outcome = decision.outcome) {
            DecisionOutcome.Handled -> {
                publication.stage(decision, inputId, input)
                commit(decision.snapshot)
            }

            is DecisionOutcome.Ignored -> {
                observe { it.onIgnored(inputId, input, outcome.reason) }
            }

            is DecisionOutcome.Failed -> {
                observe { it.onFailed(inputId, input, outcome.failure) }
                throw outcome.cause
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun decideAndObserve(
        snapshot: MachineSnapshot<C>,
        input: MachineInput<A>,
        inputId: InputAttribution,
    ): Decision<C, CMD, E> {
        val explained =
            when {
                observers.any { it is DecisionMicrostepObserver } -> {
                    val observed = machine.decideWithMicrosteps(snapshot, input)
                    val description = observed.describeSteps()
                    observe { observer -> (observer as? DecisionMicrostepObserver)?.onMicrosteps(inputId, description) }
                    ExplainedDecision(observed.decision, observed.explanation)
                }

                observers.any { it is DecisionExplanationObserver || it is DecisionTraceObserver<*, *, *, *> } -> {
                    machine.decideExplained(snapshot, input)
                }

                else -> {
                    return machine.decide(snapshot, input)
                }
            }
        observe { observer ->
            (observer as? DecisionExplanationObserver)?.onExplained(inputId, explained.explanation)
            (observer as? DecisionTraceObserver<C, A, CMD, E>)?.onDecided(inputId, input, explained)
        }
        return explained.decision
    }
}
