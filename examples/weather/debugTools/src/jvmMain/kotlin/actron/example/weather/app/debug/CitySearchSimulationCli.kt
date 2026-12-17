package actron.example.weather.app.debug

import actron.example.weather.feature.cities.presentation.CitySearchAction
import actron.statechart.machine.ActionExplanation
import actron.statechart.machine.DecisionOutcome
import kotlin.time.Duration.Companion.milliseconds

internal fun main() {
    val session = CitySearchSimulation()
    println("Offline City Search. Commands: show, query <text>, result <revision>, retry, tick <ms>, next, quit")
    println(session.describeState())
    while (true) {
        val line = readlnOrNull() ?: return
        if (line.trim() == "quit") return
        try {
            println(session.execute(line))
        } catch (error: IllegalArgumentException) {
            println(error.message.orEmpty())
        }
    }
}

internal fun CitySearchSimulation.execute(line: String): String {
    val command = line.trimStart().substringBefore(' ')
    val payload = line.trimStart().substringAfter(' ', "")
    return when (command) {
        "show" -> describeState()
        "query" -> submit(CitySearchAction.ChangeQuery(payload))
        "result" -> submit(CitySearchAction.Found(payload.trim().toLong(), emptyList()))
        "retry" -> submit(CitySearchAction.Retry)
        "tick" -> "${advance(payload.trim().toLong().milliseconds).size} timer decision(s); ${describeState()}"
        "next" -> "${nextTimer().size} timer decision(s); ${describeState()}"
        else -> "Unknown command: $command"
    }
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
