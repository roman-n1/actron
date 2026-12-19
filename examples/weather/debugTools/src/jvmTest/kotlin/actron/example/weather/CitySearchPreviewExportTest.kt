package actron.example.weather

import actron.example.weather.feature.cities.presentation.CitySearchMachine
import actron.statechart.test.MachineCoverageRecorder
import actron.statechart.test.behaviouralSnapshot
import kotlinx.serialization.json.Json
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

    private fun readFixture(): String = File(checkNotNull(System.getProperty("actron.weather.citySearchSource"))).readText()
}
