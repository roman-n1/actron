package actron.statechart.test

/** An unresolved pair becomes an equivalence only at the closed-table fixed point. */
internal sealed interface FinitePairFinding {
    data object Indistinguishable : FinitePairFinding

    data object StateObservationDiffers : FinitePairFinding

    data class StepObservationDiffers(
        val input: Int,
    ) : FinitePairFinding

    data class ContinuationDiffers(
        val input: Int,
        val successor: Int,
    ) : FinitePairFinding
}

/** Synchronous rounds establish shortest witnesses without retaining every path. */
internal class FinitePairRefinement<StateO : Any, StepO : Any>(
    private val observations: List<StateO>,
    private val cells: List<List<FiniteCell<StepO>>>,
    private val alphabetSize: Int,
) {
    private val size = observations.size

    fun refine(): List<FinitePairFinding> {
        var current: List<FinitePairFinding> =
            List(size * size) { pair ->
                if (observations[pair / size] == observations[pair % size]) {
                    FinitePairFinding.Indistinguishable
                } else {
                    FinitePairFinding.StateObservationDiffers
                }
            }
        while (true) {
            val next =
                current.mapIndexed { pair, finding ->
                    if (finding == FinitePairFinding.Indistinguishable) distinguish(pair, current) else finding
                }
            if (next == current) return next
            current = next
        }
    }

    private fun distinguish(
        pair: Int,
        previous: List<FinitePairFinding>,
    ): FinitePairFinding {
        val left = cells[pair / size]
        val right = cells[pair % size]
        for (input in 0 until alphabetSize) {
            val a = left[input]
            val b = right[input]
            if (a.observation != b.observation) return FinitePairFinding.StepObservationDiffers(input)
            val successor = a.target * size + b.target
            if (previous[successor] != FinitePairFinding.Indistinguishable) return FinitePairFinding.ContinuationDiffers(input, successor)
        }
        return FinitePairFinding.Indistinguishable
    }
}

internal class FinitePairEvidence<S : Any, I : Any>(
    ids: List<S>,
    private val alphabet: List<I>,
    private val findings: List<FinitePairFinding>,
) {
    private val indices = ids.withIndex().associate { it.value to it.index }

    fun compare(
        left: S,
        right: S,
    ): FiniteStateComparison<I> {
        require(left in indices && right in indices) { "[Actron] Finite audit comparison requires declared configurations" }
        val pair = indices.getValue(left) * indices.size + indices.getValue(right)
        if (findings[pair] == FinitePairFinding.Indistinguishable) return FiniteStateComparison.Equivalent
        return witness(pair)
    }

    private fun witness(start: Int): FiniteStateComparison.Distinguished<I> {
        val inputs = mutableListOf<I>()
        var pair = start
        while (true) {
            when (val finding = findings[pair]) {
                FinitePairFinding.Indistinguishable -> {
                    error("[Actron] Broken finite audit witness")
                }

                FinitePairFinding.StateObservationDiffers -> {
                    return FiniteStateComparison.Distinguished(inputs.toList(), FiniteDifference.StateObservation)
                }

                is FinitePairFinding.StepObservationDiffers -> {
                    inputs.add(alphabet[finding.input])
                    return FiniteStateComparison.Distinguished(inputs.toList(), FiniteDifference.StepObservation)
                }

                is FinitePairFinding.ContinuationDiffers -> {
                    inputs.add(alphabet[finding.input])
                    pair = finding.successor
                }
            }
        }
    }
}
