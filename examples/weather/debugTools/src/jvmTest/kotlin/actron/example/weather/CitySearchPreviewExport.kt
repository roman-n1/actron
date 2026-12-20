package actron.example.weather

import actron.example.weather.feature.cities.presentation.CitySearchAction
import actron.example.weather.feature.cities.presentation.CitySearchEvent
import actron.example.weather.feature.cities.presentation.CitySearchState
import actron.statechart.Trigger
import actron.statechart.machine.DefinitionId
import actron.statechart.machine.DefinitionVersion
import actron.statechart.machine.Machine
import actron.statechart.machine.MachineInput
import actron.statechart.test.MachineCoverageRecorder
import actron.statechart.test.MachineScenario
import actron.statechart.test.ModelSource
import actron.statechart.test.behaviouralSnapshot
import java.io.File
import java.security.MessageDigest

internal const val CITY_SEARCH_SOURCE =
    "examples/weather/shared/src/commonMain/kotlin/actron/example/weather/feature/cities/presentation/CitySearchMachine.kt"

private const val MODEL_NAME = "city-search.actron.json"

/** An explicit JVM developer task: reads source, but never opens the app or invokes its repository. */
object CitySearchPreviewExport {
    @JvmStatic
    fun main(args: Array<String>) {
        val source = File(args[0], CITY_SEARCH_SOURCE).readText().replace("\r\n", "\n").replace('\r', '\n')
        val inputs =
            when (val mode = args.getOrElse(2) { "graph" }) {
                "graph" -> emptyList()
                "retry" -> generatedCitySearchRetry()
                else -> error("Unknown City Search preview mode: $mode")
            }
        val model = citySearchPreviewSnapshot(source, inputs)
        val output = File(args[1]).apply { mkdirs() }
        File(output, MODEL_NAME).writeText(model)
        File(output, "$MODEL_NAME.sources.txt").writeText("actron-source-map-v1\n${previewStamp(model)}\n$CITY_SEARCH_SOURCE\t${previewStamp(source)}\n")
    }
}

/** The exported declarations and observations come from the same offline definition. */
internal fun citySearchPreviewSnapshot(
    source: String,
    inputs: List<MachineInput<CitySearchAction>> = emptyList(),
): String {
    val scenarioModel = citySearchRetryModel()
    val machine = scenarioModel.machine
    val coverage =
        if (inputs.isEmpty()) {
            MachineCoverageRecorder(machine).snapshot()
        } else {
            scenarioModel
                .record(MachineScenario("City Search preview", inputs))
                .also { it.assertSuccess() }
                .coverage
        }
    return machine.behaviouralSnapshot(coverage, citySearchPreviewSources(machine, source)).toJson()
}

/** Maps two deliberately scoped declarations; other nodes/transitions remain visible but unmapped. */
internal fun citySearchPreviewSources(
    machine: Machine<CitySearchState, CitySearchAction, Unit, CitySearchEvent>,
    source: String,
): Map<String, ModelSource> {
    require(machine.id == DefinitionId("city-search") && machine.version == DefinitionVersion("19"))
    val lines = source.lines().withIndex().toList()
    val errorState = lines.single { (_, line) -> line.trim() == """state<CitySearchState.Error>(id = StateId("Error")) {""" }
    val memberIndent = errorState.value.indexOfFirst { !it.isWhitespace() } + 4
    val errorBlock =
        lines
            .drop(errorState.index + 1)
            .takeWhile { (_, line) -> line.isBlank() || line.indexOfFirst { !it.isWhitespace() } >= memberIndent }
    return listOf(
        CitySearchAction.Retry to "on<CitySearchAction.Retry> {",
        CitySearchAction.ChangeQuery("Synthetic preview") to "on<CitySearchAction.ChangeQuery> {",
    ).associate { (action, anchor) ->
        val sourceLine = errorBlock.single { (_, line) -> line == " ".repeat(memberIndent) + anchor }.index + 1
        val edge =
            machine.chart.transitions.withIndex().single { (_, transition) ->
                val trigger = transition.trigger
                transition.source.value == "Error" && transition.target.value == "QueryChanged" && trigger is Trigger.OnAction && trigger.matcher.matches(action)
            }
        "transition:${edge.index}" to ModelSource(CITY_SEARCH_SOURCE, sourceLine)
    }
}

private fun previewStamp(value: String): String =
    MessageDigest
        .getInstance("SHA-256")
        .digest(value.encodeToByteArray())
        .joinToString("") { "%02x".format(it) }
