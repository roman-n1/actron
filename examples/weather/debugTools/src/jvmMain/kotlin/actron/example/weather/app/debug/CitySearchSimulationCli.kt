package actron.example.weather.app.debug

import actron.example.weather.feature.cities.presentation.CitySearchAction
import actron.statechart.machine.ActionExplanation
import actron.statechart.machine.DecisionOutcome
import java.io.IOException

internal fun main() {
    val console = CitySearchConsole()
    println("Offline City Search. Commands: show, query <text>, result <revision>, retry, tick <ms>, next, history, back, reset,")
    println("save <file>, replay <file>, quit")
    println(console.execute("show"))
    while (true) {
        val line = readlnOrNull() ?: return
        if (line.trim() == "quit") return
        try {
            println(console.execute(line))
        } catch (error: IllegalArgumentException) {
            println(error.message.orEmpty())
        } catch (error: IOException) {
            println("Scenario I/O failed: ${error.message.orEmpty()}")
        }
    }
}

internal class CitySearchConsole {
    private var run = CitySearchScenarioRun()

    val scenarioHeader get() = run.header

    fun execute(line: String): String {
        val text = line.trimStart()
        val command = text.substringBefore(' ')
        val payload = text.substringAfter(' ', "")
        val simulation = run.simulation
        return when (command) {
            "show" -> {
                simulation.describeState()
            }

            "history" -> {
                simulation.describeHistory()
            }

            "back" -> {
                if (run.back()) "Back: ${simulation.describeState()}" else "No earlier step; ${simulation.describeState()}"
            }

            "reset" -> {
                run = CitySearchScenarioRun()
                "Reset: ${run.simulation.describeState()}"
            }

            "next" -> {
                val before = simulation.now
                val count = simulation.nextTimer().size
                val elapsed = simulation.now - before
                if (count > 0) run.remember(CitySearchScenarioStep.Tick(elapsed.inWholeMilliseconds))
                "$count timer decision(s); ${simulation.describeState()}"
            }

            "query", "result", "retry", "tick" -> {
                run.execute(parseScenarioStep(text))
            }

            "save" -> {
                writeScenario(scenarioPath(payload), run)
                "Scenario saved (includes query text)."
            }

            "replay" -> {
                replay(payload)
            }

            else -> {
                "Unknown command: $command"
            }
        }
    }

    private fun replay(payload: String): String {
        val candidate = CitySearchScenarioRun()
        val steps = readScenario(scenarioPath(payload), candidate.header)
        val results = steps.map(candidate::execute)
        run = candidate
        return (listOf("Replayed ${steps.size} step(s).") + results).joinToString("\n")
    }
}

internal fun CitySearchSimulation.applyScenarioStep(step: CitySearchScenarioStep): String =
    when (step) {
        is CitySearchScenarioStep.Query -> submit(CitySearchAction.ChangeQuery(step.text))
        is CitySearchScenarioStep.Result -> submit(CitySearchAction.Found(step.revision, emptyList()))
        CitySearchScenarioStep.Retry -> submit(CitySearchAction.Retry)
        is CitySearchScenarioStep.Tick -> "${advance(step.duration).size} timer decision(s); ${describeState()}"
    }

private fun CitySearchSimulation.submit(action: CitySearchAction): String {
    val examined = inspect(listOf(action)).actions.single()
    val explanation = examined.explanation
    val detail = if (explanation is ActionExplanation.Rejected) "\n${explanation.rejection.describe()}" else ""
    val result =
        when (val outcome = dispatch(action).outcome) {
            DecisionOutcome.Handled -> "handled"
            is DecisionOutcome.Ignored -> "ignored: ${outcome.reason}"
            is DecisionOutcome.Failed -> "failed: ${outcome.failure.typeLabel}"
        }
    return "Eligibility: ${examined.availability}; decision: $result\n${describeState()}$detail"
}

private fun CitySearchSimulation.describeState(): String {
    val declared = inspect(emptyList()).declared.joinToString { it.matcher.name }
    val nodes = snapshot.configuration.active.joinToString { it.value }
    return "$now [$nodes], query=${snapshot.context.query}, search revision=${snapshot.context.revision}; declared: $declared"
}

private fun CitySearchSimulation.describeHistory(): String {
    val steps = history.map { "${it.now} [${it.snapshot.configuration.active.joinToString { node -> node.value }}]" }
    return (steps + "Current: ${describeState()}").joinToString("\n")
}
