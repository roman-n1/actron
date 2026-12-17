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
    private val branch = start()

    val now get() = branch.now
    val snapshot get() = branch.snapshot

    fun inspect(actions: Iterable<CitySearchAction>) = machine.availableActions(snapshot, actions)

    fun dispatch(action: CitySearchAction) = branch.dispatch(action)

    fun advance(duration: Duration) = branch.advance(duration)

    fun nextTimer() =
        if (snapshot.timers.isEmpty()) {
            emptyList()
        } else {
            val until = snapshot.timers.values.minOf { it.deadline } - now
            branch.advance(until.coerceAtLeast(Duration.ZERO))
        }

    private fun start(): Branch<CitySearchState, CitySearchAction, Unit, CitySearchEvent> {
        val zero = MachineTime.Zero
        val initial = machine.decide(machine.initialSnapshot(CitySearchState.Idle()), MachineInput.Start(zero))
        check(initial.isHandled && initial.commands.isEmpty()) { "City Search must start without external work" }
        return Branch(machine, ExecutorCheckpoint(initial.snapshot, zero))
    }
}
