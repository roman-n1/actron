package actron.statechart.test

/** One configuration of a caller-declared finite model and its contract-visible observation. */
data class FiniteModelState<S : Any, O : Any>(
    val id: S,
    val observation: O,
)

/** Exactly one row for each configuration/input pair, including explicitly ignored inputs. */
data class FiniteModelTransition<S : Any, I : Any, O : Any>(
    val source: S,
    val input: I,
    val target: S,
    val observation: O,
)

/** The first observation that differs along a distinguishing sequence. */
enum class FiniteDifference {
    StateObservation,
    StepObservation,
}

/** A shortest path from a declared legal entry, in the same alphabet as the audit. */
data class FiniteModelPath<S : Any, I : Any>(
    val entry: S,
    val inputs: List<I>,
)

sealed interface FiniteStateComparison<out I : Any> {
    /** Indistinguishable for every continuation in the supplied, closed finite model. */
    data object Equivalent : FiniteStateComparison<Nothing>

    /** A shortest distinguishing input sequence; empty if the initial observations differ. */
    data class Distinguished<I : Any>(
        val inputs: List<I>,
        val difference: FiniteDifference,
    ) : FiniteStateComparison<I>
}

/**
 * The reachable partition of the supplied model, not an instruction to merge runtime states.
 * Reachable paths and lists retain configuration declaration order. [compare] also supports explicitly declared unreachable configurations.
 */
class FiniteModelAudit<S : Any, I : Any> internal constructor(
    val reachablePaths: Map<S, FiniteModelPath<S, I>>,
    val unreachable: List<S>,
    val equivalenceClasses: List<List<S>>,
    private val evidence: FinitePairEvidence<S, I>,
) {
    val reachable: List<S> get() = reachablePaths.keys.toList()

    fun compare(
        left: S,
        right: S,
    ): FiniteStateComparison<I> = evidence.compare(left, right)
}

/**
 * Audits a bounded, total deterministic transition table. Every legal initial and restore
 * configuration must be included in [entries]. The caller supplies immutable equality values
 * for state and step observations, including outcomes, ordered commands/events, timers,
 * cancellation, and any domain data required by the intended contract.
 *
 * Invalid, incomplete, or oversized tables are rejected rather than reported equivalent.
 * Limits: at most 128 configurations and 64 distinct inputs. No machine or live effect runs.
 * A complete answer is relative only to the declared finite model and observation contract.
 */
fun <S : Any, I : Any, StateO : Any, StepO : Any> auditFiniteModel(
    states: List<FiniteModelState<S, StateO>>,
    inputs: List<I>,
    entries: List<S>,
    transitions: List<FiniteModelTransition<S, I, StepO>>,
): FiniteModelAudit<S, I> = FiniteModelTable(states, inputs, entries, transitions).audit()
