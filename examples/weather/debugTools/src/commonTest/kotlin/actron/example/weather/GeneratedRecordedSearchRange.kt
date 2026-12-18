package actron.example.weather

import actron.example.weather.core.domain.City
import actron.example.weather.feature.cities.domain.CityOption
import actron.example.weather.feature.cities.presentation.CitySearchAction
import actron.statechart.machine.MachineInput
import actron.statechart.machine.MachineTime
import actron.statechart.machine.TimerId
import kotlin.time.Duration.Companion.milliseconds

// Generated offline fixture: setup restores the selected checkpoint, including its timers.
internal fun generatedRecordedSearchRange(): RecordedSearchInputs =
    RecordedSearchInputs(
        setup =
            listOf(
                MachineInput.Start(MachineTime(0.milliseconds)),
                MachineInput.Dispatch(CitySearchAction.ChangeQuery("London"), MachineTime(0.milliseconds)),
                MachineInput.TimerFired(TimerId(1L), MachineTime(350.milliseconds)),
                MachineInput.Dispatch(CitySearchAction.ChangeQuery("Paris"), MachineTime(351.milliseconds)),
            ),
        selected =
            listOf(
                MachineInput.TimerFired(TimerId(2L), MachineTime(701.milliseconds)),
                MachineInput.Dispatch(CitySearchAction.Found(1L, listOf(CityOption(City("London", 51.5, -0.12)))), MachineTime(702.milliseconds)),
            ),
    )
