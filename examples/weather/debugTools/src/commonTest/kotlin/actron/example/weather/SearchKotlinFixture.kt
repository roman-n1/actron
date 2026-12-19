package actron.example.weather

import actron.example.weather.feature.cities.domain.CityOption
import actron.example.weather.feature.cities.presentation.CitySearchAction
import actron.statechart.machine.MachineInput
import kotlin.time.Duration.Companion.milliseconds

/** Renders typed offline inputs only. Neither display recordings nor graph labels can supply source. */
internal fun renderSearchKotlinFixture(
    importCities: Boolean = false,
    body: StringBuilder.() -> Unit,
): String =
    buildString {
        appendLine("package actron.example.weather")
        appendLine()
        if (importCities) {
            appendLine("import actron.example.weather.core.domain.City")
            appendLine("import actron.example.weather.feature.cities.domain.CityOption")
        }
        appendLine("import actron.example.weather.feature.cities.presentation.CitySearchAction")
        appendLine("import actron.statechart.machine.MachineInput")
        appendLine("import actron.statechart.machine.MachineTime")
        appendLine("import actron.statechart.machine.TimerId")
        appendLine("import kotlin.time.Duration.Companion.milliseconds")
        appendLine()
        body()
    }.also { require(it.length <= 32_768) { "Generated Kotlin fixture exceeds 32 KiB" } }

internal fun StringBuilder.appendSearchInputList(
    inputs: List<MachineInput<CitySearchAction>>,
    indent: String,
    suffix: String = "",
) {
    if (inputs.isEmpty()) {
        appendLine("${indent}emptyList()$suffix")
        return
    }
    appendLine("${indent}listOf(")
    for (input in inputs) appendLine("$indent    ${renderSearchInput(input)},")
    appendLine("$indent)$suffix")
}

internal fun renderSearchInput(input: MachineInput<CitySearchAction>): String {
    val time = input.now.sinceStart
    require(time.isFinite() && time >= 0.milliseconds && time == time.inWholeMilliseconds.milliseconds) {
        "Only nonnegative whole-millisecond timestamps can be exported"
    }
    val at = "MachineTime(${time.inWholeMilliseconds}.milliseconds)"
    return when (input) {
        is MachineInput.Start -> "MachineInput.Start($at)"
        is MachineInput.TimerFired -> "MachineInput.TimerFired(TimerId(${input.timer.value}L), $at)"
        is MachineInput.Dispatch -> "MachineInput.Dispatch(${renderAction(input.action)}, $at)"
        else -> throw IllegalArgumentException("This Kotlin fixture only supports start, timer, and typed search actions")
    }
}

private fun renderAction(action: CitySearchAction): String =
    when (action) {
        is CitySearchAction.ChangeQuery -> {
            "CitySearchAction.ChangeQuery(${kotlinLiteral(action.query)})"
        }

        CitySearchAction.Retry -> {
            "CitySearchAction.Retry"
        }

        is CitySearchAction.Found -> {
            val options = action.results.joinToString(", ", transform = ::renderCity)
            "CitySearchAction.Found(${action.revision}L, listOf($options))"
        }

        is CitySearchAction.Failed -> {
            "CitySearchAction.Failed(${action.revision}L, ${kotlinLiteral(action.message)})"
        }

        else -> {
            throw IllegalArgumentException("This Kotlin fixture only supports ChangeQuery, Retry, Found, and Failed")
        }
    }

private fun renderCity(option: CityOption): String {
    val city = option.city
    require(city.latitude.isFinite() && city.longitude.isFinite()) { "City coordinates must be finite" }
    val base = "City(${kotlinLiteral(city.name)}, ${city.latitude}, ${city.longitude})"
    return if (option.region.isEmpty()) "CityOption($base)" else "CityOption($base, ${kotlinLiteral(option.region)})"
}

private fun kotlinLiteral(text: String): String =
    buildString {
        append('"')
        for (char in text) {
            when {
                char == '"' || char == '\\' || char == '$' -> append('\\').append(char)
                char in ' '..'~' -> append(char)
                else -> append("\\u").append(char.code.toString(16).padStart(4, '0'))
            }
        }
        append('"')
    }
