package actron.example.weather.app.debug

import actron.developer.replay.DeveloperReplayRegistry
import actron.developer.replay.NamedReplayMachine
import actron.developer.replay.ReplayDefinitionKey
import actron.developer.replay.TypedReplayRegistration
import actron.developer.replay.inspectDeveloperReplayArtifact
import actron.example.weather.core.domain.City
import actron.example.weather.core.mvi.NoEvent
import actron.example.weather.feature.cities.presentation.CitySearchMachine
import actron.example.weather.feature.currentweather.presentation.CurrentWeatherAction
import actron.example.weather.feature.currentweather.presentation.CurrentWeatherMachine
import actron.example.weather.feature.currentweather.presentation.CurrentWeatherState
import actron.example.weather.feature.weather.domain.WeatherReading
import actron.example.weather.feature.weather.domain.WeatherRepository
import actron.statechart.test.MachineTestDriver
import actron.timetravel.MachineRecorder
import actron.timetravel.RecordingCodec
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

private val currentWeatherCodec =
    RecordingCodec(CurrentWeatherState.serializer(), CurrentWeatherAction.serializer(), Unit.serializer(), NoEvent.serializer())

/** App-owned trusted developer main; registers existing CurrentWeather and CitySearch definitions. */
object WeatherDeveloperReplayHost {
    @JvmStatic
    fun main(args: Array<String>) {
        println(inspect(args))
    }

    internal fun inspect(args: Array<String>): JsonObject {
        var repositoryCalls = 0
        val machine =
            CurrentWeatherMachine.create(
                WeatherRepository {
                    repositoryCalls++
                    error("Developer replay must not execute a Weather repository")
                },
            )
        val registration =
            TypedReplayRegistration(
                ReplayDefinitionKey(machine.id.value, machine.version.value),
                currentWeatherCodec,
                listOf(NamedReplayMachine("current-weather-app", machine)),
                { snapshot ->
                    buildJsonObject {
                        // Explicit app-owned projection: do not expose city, coordinates, reading, time or failure.
                        put(
                            "phase",
                            when (snapshot.context) {
                                is CurrentWeatherState.Ready -> "Ready"
                                is CurrentWeatherState.Loading -> "Loading"
                                is CurrentWeatherState.Success -> "Success"
                                is CurrentWeatherState.Error -> "Error"
                            },
                        )
                    }
                },
            )
        val search =
            CitySearchMachine.create {
                repositoryCalls++
                error("Developer replay must not execute a CitySearch repository")
            }
        val searchRegistration =
            TypedReplayRegistration(
                ReplayDefinitionKey(search.id.value, search.version.value),
                citySearchTypedCodec,
                listOf(NamedReplayMachine("city-search-app", search)),
                { snapshot -> buildJsonObject { put("phase", snapshot.context.typedQaPhase()) } },
            )
        val result = inspectDeveloperReplayArtifact(args, DeveloperReplayRegistry(listOf(registration, searchRegistration), emptyList()))
        check(repositoryCalls == 0)
        return result
    }
}

private suspend fun TestScope.exportCurrentWeather(file: Path) {
    val city = City("PRIVATE_FIXTURE_CITY", 1.0, 2.0)
    var repositoryCalls = 0
    val machine =
        CurrentWeatherMachine.create(
            WeatherRepository { requested ->
                repositoryCalls++
                WeatherReading(requested, 18.0, 17.0, 1.0, 0, "SYNTHETIC_PRIVATE_READING")
            },
        )
    val initial: CurrentWeatherState = CurrentWeatherState.Ready(city)
    val recorder = MachineRecorder(machine, initial)
    val driver = MachineTestDriver(machine, initial, this, observers = listOf(recorder))
    try {
        driver.start()
        driver.send(CurrentWeatherAction.Refresh)
        assertIs<CurrentWeatherState.Success>(driver.snapshot.context)
        assertEquals(1, repositoryCalls)
        val recording = currentWeatherCodec.encode(recorder.recording())
        assertTrue(recording.contains("PRIVATE_FIXTURE_CITY"))
        Files.writeString(file, recording)
    } finally {
        driver.close()
    }
}

/** App-owned typed export is deliberately a separate developer action, not an ordinary app export. */
object WeatherDeveloperReplayExport {
    @JvmStatic
    fun main(args: Array<String>) {
        val selected: Path = Path.of(args.single())
        runTest { exportCurrentWeather(selected) }
    }
}

class WeatherDeveloperReplayTest {
    @Test
    fun actualWeatherStoreRecordingIsPurelyReplayedAndProjectedByAppOwner() =
        runTest {
            val file: Path = Files.createTempFile("actron-current-weather-replay-", ".json")
            try {
                exportCurrentWeather(file)
                val report = WeatherDeveloperReplayHost.inspect(arrayOf(file.toString())).toString()
                assertTrue(report.contains("current-weather"))
                assertTrue(report.contains("matched"))
                assertTrue(report.contains("Loading") && report.contains("Success"))
                assertFalse(report.contains("PRIVATE_FIXTURE_CITY"))
                assertFalse(report.contains("SYNTHETIC_PRIVATE_READING"))
                assertFalse(report.contains("regression"))
            } finally {
                Files.deleteIfExists(file)
            }
        }
}
