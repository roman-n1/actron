package actron.example.weather

import actron.example.weather.feature.cities.presentation.CitySearchAction
import actron.statechart.machine.MachineInput
import actron.statechart.machine.MachineTime
import actron.statechart.machine.TimerId
import kotlin.time.Duration.Companion.milliseconds

// Generated offline fixture: City Search v19, exact Retry edge, virtual timers.
internal fun generatedCitySearchRetry(): List<MachineInput<CitySearchAction>> =
    listOf(
        MachineInput.Start(MachineTime(0.milliseconds)),
        MachineInput.Dispatch(CitySearchAction.ChangeQuery("Paris"), MachineTime(0.milliseconds)),
        MachineInput.TimerFired(TimerId(1L), MachineTime(350.milliseconds)),
        MachineInput.Dispatch(CitySearchAction.Failed(1L, "Synthetic offline loss"), MachineTime(350.milliseconds)),
        MachineInput.Dispatch(CitySearchAction.Retry, MachineTime(350.milliseconds)),
        MachineInput.TimerFired(TimerId(2L), MachineTime(700.milliseconds)),
    )
