package actron.example.weather.app.debug

import actron.example.weather.feature.cities.presentation.CitySearchAction
import actron.example.weather.feature.cities.presentation.CitySearchEvent
import actron.example.weather.feature.cities.presentation.CitySearchMachine
import actron.example.weather.feature.cities.presentation.CitySearchState
import actron.statechart.machine.ExecutorCheckpoint
import actron.statechart.machine.MachineInput
import actron.statechart.machine.MachineTime
import actron.statechart.machine.availableActions
import actron.timetravel.Branch
import kotlin.time.Duration

/** Offline debug session over the real search definition. Branch owns the clock and snapshot. */
internal class CitySearchSimulation {
    private val machine = CitySearchMachine.create { error("Offline simulation must not call the repository") }
    private val initial = start()
    private var branch = Branch(machine, initial)
    private val previous = ArrayDeque<ExecutorCheckpoint<CitySearchState, Unit>>()

    val history get() = previous.toList()

    val now get() = branch.now
    val snapshot get() = branch.snapshot

    fun inspect(actions: Iterable<CitySearchAction>) = machine.availableActions(snapshot, actions)

    fun dispatch(action: CitySearchAction) = rememberStep { dispatch(action) }

    fun advance(duration: Duration) = rememberStep { advance(duration) }

    fun back(): Boolean {
        if (previous.isEmpty()) return false
        branch = Branch(machine, previous.removeLast())
        return true
    }

    fun reset() {
        branch = Branch(machine, initial)
        previous.clear()
    }

    private fun <T : Any> rememberStep(operation: Branch<CitySearchState, CitySearchAction, Unit, CitySearchEvent>.() -> T): T {
        val before = branch.checkpoint
        val result = branch.operation()
        if (previous.size == MAX_REWIND_STEPS) previous.removeFirst()
        previous.addLast(before)
        // The console keeps checkpoints, not the Branch's cumulative list of decisions.
        branch = Branch(machine, branch.checkpoint)
        return result
    }

    fun nextTimer() =
        if (snapshot.timers.isEmpty()) {
            emptyList()
        } else {
            val until = snapshot.timers.values.minOf { it.deadline } - now
            advance(until.coerceAtLeast(Duration.ZERO))
        }

    private fun start(): ExecutorCheckpoint<CitySearchState, Unit> {
        val zero = MachineTime.Zero
        val initial = machine.decide(machine.initialSnapshot(CitySearchState.Idle()), MachineInput.Start(zero))
        check(initial.isHandled && initial.commands.isEmpty()) { "City Search must start without external work" }
        return ExecutorCheckpoint(initial.snapshot, zero)
    }
}

private const val MAX_REWIND_STEPS = 128
