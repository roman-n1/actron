package actron.example.weather

import actron.example.weather.feature.cities.presentation.CitySearchAction
import actron.statechart.machine.MachineInput
import actron.statechart.machine.MachineTime
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class GeneratedCitySearchRetrySourceTest {
    @Test
    fun writesKotlinThatMatchesTheCompiledFixture() {
        val witness = assertIs<RetrySearchResult.Witness>(findCitySearchRetry())
        val source = renderCitySearchRetryKotlin(witness)
        val compiled = File("src/commonTest/kotlin/actron/example/weather/GeneratedCitySearchRetry.kt").readText()
        assertEquals(compiled.replace("\r\n", "\n"), source)
        val output = File("build/generated-scenarios/kotlin/GeneratedCitySearchRetry.kt")
        output.parentFile.mkdirs()
        output.writeText(source)
        println("Generated Kotlin scenario: ${output.absolutePath}")
    }

    @Test
    fun escapesFailurePayloadAsDataNotKotlinCode() {
        val input = MachineInput.Dispatch(CitySearchAction.Failed(17, "bad \"path\" \\ \$\n雪"), MachineTime.Zero)
        assertEquals(
            """MachineInput.Dispatch(CitySearchAction.Failed(17L, "bad \"path\" \\ \$\u000a\u96ea"), MachineTime(0.milliseconds))""",
            renderSearchInput(input),
        )
    }
}
