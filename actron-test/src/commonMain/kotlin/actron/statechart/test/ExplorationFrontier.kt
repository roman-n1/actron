package actron.statechart.test

import actron.core.Action
import actron.core.Event
import actron.statechart.machine.Machine
import actron.statechart.machine.MachineSnapshot
import actron.statechart.machine.MachineTime

internal enum class ExplorationFrontierMode {
    Exhaustive,
    ExactSnapshotExpansion,
}

internal data class ExplorationFrontierMetrics(
    val peakPending: Int,
    val retainedKeys: Int,
)

/** Only the deliberately restricted stateless probe may opt in to sharing expansion. */
internal class ExplorationFrontier<C : Any, A : Action, CMD : Any, E : Event>(
    private val mode: ExplorationFrontierMode,
    private val contextDiscriminator: (C) -> Any,
    private val trackMetrics: Boolean,
) {
    private data class Key<C : Any>(
        val snapshot: MachineSnapshot<C>,
        val contextKey: Any,
        val time: MachineTime,
        val depth: Int,
        val coverage: MachineCoverage,
    )

    private val pending = ArrayDeque<ExplorationPath<C, A, CMD, E>>()
    private val expanded by lazy(LazyThreadSafetyMode.NONE) { mutableSetOf<Key<C>>() }
    private var peakPending = 0

    fun offer(path: ExplorationPath<C, A, CMD, E>) {
        if (mode == ExplorationFrontierMode.ExactSnapshotExpansion) {
            val key = Key(path.snapshot, contextDiscriminator(path.snapshot.context), path.now, path.depth, path.coverage)
            if (!expanded.add(key)) return
        }
        pending.addLast(path)
        if (trackMetrics) peakPending = maxOf(peakPending, pending.size)
    }

    fun isNotEmpty(): Boolean = pending.isNotEmpty()

    fun removeFirst(): ExplorationPath<C, A, CMD, E> = pending.removeFirst()

    fun metrics(): ExplorationFrontierMetrics = ExplorationFrontierMetrics(peakPending, if (mode == ExplorationFrontierMode.Exhaustive) 0 else expanded.size)
}

internal data class ExplorationProbe<C : Any, A : Action>(
    val result: ExplorationReport<C, A>,
    val frontier: ExplorationFrontierMetrics,
)

/**
 * Verification only: snapshot/time-based inputs and ordinary machine invariants.
 * The explicit discriminator must distinguish all context relevant to future behavior.
 * Ordinary equality can deliberately hide domain fields. Never use an equivalence frontier
 * to run path-sensitive rules, goals or handlers.
 */
internal fun <C : Any, A : Action, CMD : Any, E : Event> Machine<C, A, CMD, E>.probeExactExpansion(
    initial: MachineSnapshot<C>,
    generator: MachineInputGenerator<C, A>,
    maxDepth: Int,
    maxDecisions: Int,
    maxFailures: Int,
    mode: ExplorationFrontierMode,
    contextDiscriminator: (C) -> Any,
): ExplorationProbe<C, A> {
    val hooks =
        ExplorationHooks<C, A, CMD, E>(
            inputs = { snapshot, now, _ -> generator.inputs(snapshot, now) },
            retainSteps = false,
            checksPerStep = 0,
            inspect = { emptyList() },
            goalsMet = { true },
        )
    val search = ModelExplorer(this, ExplorationStrategy.BreadthFirst, ExplorationLimits(maxDepth, maxDecisions, maxFailures), hooks, mode, contextDiscriminator, trackFrontier = true)
    val result = search.run(initial, MachineTime.Zero)
    return ExplorationProbe(result.report, search.frontierMetrics)
}
