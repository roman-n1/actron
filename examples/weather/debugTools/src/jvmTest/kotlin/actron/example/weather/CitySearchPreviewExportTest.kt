package actron.example.weather

import actron.example.weather.feature.cities.presentation.CitySearchAction
import actron.example.weather.feature.cities.presentation.CitySearchMachine
import actron.statechart.machine.MachineInput
import actron.statechart.test.MachineCoverageRecorder
import actron.statechart.test.behaviouralSnapshot
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class CitySearchPreviewExportTest {
    @Test
    fun bindsOnlyTheTwoErrorTransitionsToTheirActualKotlinDeclarations() {
        val content = readFixture()
        val machine = CitySearchMachine.create { error("Offline preview cannot call the repository") }
        val mapped = citySearchPreviewSources(machine, content)
        val export = machine.behaviouralSnapshot(MachineCoverageRecorder(machine).snapshot(), mapped).toJson()
        val root = Json.parseToJsonElement(export).jsonObject
        val edges =
            root
                .getValue("model")
                .jsonObject
                .getValue("transitions")
                .jsonArray
                .map { it.jsonObject }
        assertEquals(2, mapped.size)
        assertTrue(edges.size > mapped.size, "Unmapped model edges remain visible")
        val parallel =
            edges.filter { edge ->
                edge.getValue("source").jsonPrimitive.content == "Error" && edge.getValue("target").jsonPrimitive.content == "QueryChanged"
            }
        assertEquals(mapped.keys, parallel.mapTo(mutableSetOf()) { it.getValue("id").jsonPrimitive.content })
        val declarations =
            parallel
                .map { edge ->
                    val location = mapped.getValue(edge.getValue("id").jsonPrimitive.content)
                    assertEquals(CITY_SEARCH_SOURCE, location.path)
                    content.lines()[location.line - 1].trim()
                }.toSet()
        assertEquals(setOf("on<CitySearchAction.ChangeQuery> {", "on<CitySearchAction.Retry> {"), declarations)
    }

    @Test
    fun shiftsLinesWithTheSourceAndRejectsAMissingExactAnchor() {
        val content = readFixture()
        val machine = CitySearchMachine.create { error("Offline preview cannot call the repository") }
        val original = citySearchPreviewSources(machine, content)
        val shifted = citySearchPreviewSources(machine, "// Header inserted\n$content")
        assertEquals(original.mapValues { (_, source) -> source.copy(line = source.line + 1) }, shifted)
        assertFailsWith<NoSuchElementException> {
            citySearchPreviewSources(machine, content.replace("on<CitySearchAction.Retry> {", "on<CitySearchAction.Unsupported> {"))
        }
    }

    @Test
    fun recordsOnlyTheExactArrowsTakenByTheOfflineScenario() {
        val content = readFixture()
        val inputs = generatedCitySearchRetry()
        val alternate =
            inputs.map { input ->
                if (input is MachineInput.Dispatch && input.action == CitySearchAction.Retry) {
                    MachineInput.Dispatch(CitySearchAction.ChangeQuery("Paris"), input.now)
                } else {
                    input
                }
            }
        val graphOnly = Json.parseToJsonElement(citySearchPreviewSnapshot(content)).jsonObject
        val retry = Json.parseToJsonElement(citySearchPreviewSnapshot(content, inputs)).jsonObject
        val changeQuery = Json.parseToJsonElement(citySearchPreviewSnapshot(content, alternate)).jsonObject
        assertEquals(graphOnly.getValue("model"), retry.getValue("model"))
        assertEquals(retry.getValue("model"), changeQuery.getValue("model"))
        assertEquals(graphOnly.getValue("sources"), retry.getValue("sources"))
        assertTrue(
            graphOnly
                .getValue("coverage")
                .jsonObject
                .getValue("coveredTransitions")
                .jsonArray
                .isEmpty(),
        )

        fun observed(report: JsonObject): Set<Int> =
            report
                .getValue("coverage")
                .jsonObject
                .getValue("coveredTransitions")
                .jsonArray
                .mapTo(mutableSetOf()) { it.jsonPrimitive.int }

        val retryEdges = observed(retry)
        val alternateEdges = observed(changeQuery)
        assertEquals(setOf(10), retryEdges - alternateEdges)
        assertEquals(setOf(9), alternateEdges - retryEdges)
    }

    private fun readFixture(): String = File(checkNotNull(System.getProperty("actron.weather.citySearchSource"))).readText()
}
