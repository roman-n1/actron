package actron.statechart.test

internal class FiniteModelTable<S : Any, I : Any, StateO : Any, StepO : Any>(
    states: List<FiniteModelState<S, StateO>>,
    inputs: List<I>,
    entries: List<S>,
    transitions: List<FiniteModelTransition<S, I, StepO>>,
) {
    init {
        require(states.isNotEmpty() && states.size <= MAX_CONFIGURATIONS) { "[Actron] Finite audit requires 1..128 configurations" }
        require(inputs.size <= MAX_INPUTS) { "[Actron] Finite audit accepts at most 64 distinct inputs" }
        require(entries.isNotEmpty() && entries.size <= states.size) { "[Actron] Finite audit requires distinct legal entries" }
    }

    private val ids = states.map { it.id }
    private val observations = states.map { it.observation }
    private val alphabet = inputs.toList()
    private val indices = ids.withIndex().associate { it.value to it.index }
    private val cells: List<List<FiniteCell<StepO>>>
    private val starts: List<Int>

    init {
        require(indices.size == ids.size) { "[Actron] Finite audit configuration IDs must be unique" }
        require(alphabet.distinct().size == alphabet.size) { "[Actron] Finite audit accepts at most 64 distinct inputs" }
        require(entries.distinct().size == entries.size && entries.all { it in indices }) { "[Actron] Finite audit requires declared legal entries" }
        starts = entries.map(indices::getValue)
        cells = indexRows(transitions)
    }

    private fun indexRows(transitions: List<FiniteModelTransition<S, I, StepO>>): List<List<FiniteCell<StepO>>> {
        require(transitions.size == ids.size * alphabet.size) { "[Actron] Finite audit requires exactly one row per configuration/input pair" }
        val rows = transitions.associateBy { it.source to it.input }
        require(rows.size == transitions.size) { "[Actron] Finite audit contains duplicate rows" }
        val allowedInputs = alphabet.toSet()
        require(transitions.all { it.source in indices && it.target in indices && it.input in allowedInputs }) { "[Actron] Finite audit row references undeclared configurations or inputs" }
        return ids.map { source ->
            alphabet.map { input ->
                val row = rows.getValue(source to input)
                FiniteCell(indices.getValue(row.target), row.observation)
            }
        }
    }

    fun audit(): FiniteModelAudit<S, I> {
        val paths = reachabilityPaths()
        val findings = FinitePairRefinement(observations, cells, alphabet.size).refine()
        val evidence = FinitePairEvidence(ids, alphabet, findings)
        return FiniteModelAudit(
            reachablePaths = ids.indices.filter { it in paths }.associate { ids[it] to paths.getValue(it) },
            unreachable = ids.filterIndexed { index, _ -> index !in paths },
            equivalenceClasses = partition(paths.keys, findings),
            evidence = evidence,
        )
    }

    private fun reachabilityPaths(): Map<Int, FiniteModelPath<S, I>> {
        val paths = starts.associateWith { FiniteModelPath(ids[it], emptyList<I>()) }.toMutableMap()
        val pending = ArrayDeque(starts)
        while (pending.isNotEmpty()) {
            val current = pending.removeFirst()
            val path = paths.getValue(current)
            for ((input, cell) in cells[current].withIndex()) {
                if (cell.target in paths) continue
                paths[cell.target] = FiniteModelPath(path.entry, path.inputs + alphabet[input])
                pending.addLast(cell.target)
            }
        }
        return paths
    }

    private fun partition(
        reached: Set<Int>,
        findings: List<FinitePairFinding>,
    ): List<List<S>> {
        val remaining = ids.indices.filter { it in reached }.toMutableList()
        return buildList {
            while (remaining.isNotEmpty()) {
                val representative = remaining.first()
                val group = remaining.filter { findings[representative * ids.size + it] == FinitePairFinding.Indistinguishable }
                add(group.map { ids[it] })
                remaining.removeAll(group.toSet())
            }
        }
    }

    private companion object {
        const val MAX_CONFIGURATIONS = 128
        const val MAX_INPUTS = 64
    }
}

internal data class FiniteCell<O : Any>(
    val target: Int,
    val observation: O,
)
