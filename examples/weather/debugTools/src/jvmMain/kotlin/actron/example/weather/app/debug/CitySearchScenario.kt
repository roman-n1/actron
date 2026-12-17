package actron.example.weather.app.debug

import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import kotlin.time.Duration.Companion.milliseconds

private const val MAX_SCENARIO_STEPS = 512
private const val MAX_SCENARIO_BYTES = 256 * 1024
private const val MAX_QUERY_LENGTH = 512
private const val MAX_TICK_MILLISECONDS = 86_400_000L

internal sealed interface CitySearchScenarioStep {
    fun encode(): String

    data class Query(
        val text: String,
    ) : CitySearchScenarioStep {
        override fun encode() = "query $text"
    }

    data class Result(
        val revision: Long,
    ) : CitySearchScenarioStep {
        override fun encode() = "result $revision"
    }

    data object Retry : CitySearchScenarioStep {
        override fun encode() = "retry"
    }

    data class Tick(
        val milliseconds: Long,
    ) : CitySearchScenarioStep {
        val duration get() = milliseconds.milliseconds

        override fun encode() = "tick $milliseconds"
    }
}

internal class CitySearchScenarioRun {
    val simulation = CitySearchSimulation()

    val header: String
        get() = "actron-weather-scenario/1 ${simulation.snapshot.definition.value}/${simulation.snapshot.version.value}"

    private val steps = mutableListOf<CitySearchScenarioStep>()
    private var omitted = 0L

    fun execute(step: CitySearchScenarioStep): String {
        val result = simulation.applyScenarioStep(step)
        remember(step)
        return result
    }

    fun remember(step: CitySearchScenarioStep) {
        if (steps.size == MAX_SCENARIO_STEPS) {
            omitted++
        } else {
            steps += step
        }
    }

    fun back(): Boolean {
        if (!simulation.back()) return false
        if (omitted > 0) {
            omitted--
        } else {
            steps.removeLast()
        }
        return true
    }

    fun export(): ByteArray {
        require(omitted == 0L) { "Scenario exceeds $MAX_SCENARIO_STEPS steps. Rewind or reset before saving." }
        return (listOf(header) + steps.map(CitySearchScenarioStep::encode)).joinToString("\n", postfix = "\n").encodeToByteArray()
    }
}

internal fun parseScenarioStep(line: String): CitySearchScenarioStep {
    val command = line.substringBefore(' ')
    val payload = line.substringAfter(' ', "")
    return when (command) {
        "query" -> {
            require(payload.length <= MAX_QUERY_LENGTH) { "Query exceeds $MAX_QUERY_LENGTH characters." }
            CitySearchScenarioStep.Query(payload)
        }

        "result" -> {
            val revision = payload.trim().toLong()
            require(revision >= 0) { "Result revision must not be negative." }
            CitySearchScenarioStep.Result(revision)
        }

        "retry" -> {
            require(payload.isBlank()) { "Retry takes no argument." }
            CitySearchScenarioStep.Retry
        }

        "tick" -> {
            val elapsed = payload.trim().toLong()
            require(elapsed in 0..MAX_TICK_MILLISECONDS) { "Tick must be between 0 and $MAX_TICK_MILLISECONDS ms." }
            CitySearchScenarioStep.Tick(elapsed)
        }

        else -> {
            errorOnNonScenarioCommand(command)
        }
    }
}

private fun errorOnNonScenarioCommand(command: String): Nothing = throw IllegalArgumentException("Unsupported scenario command: $command")

internal fun scenarioPath(payload: String): Path {
    val text = payload.trim()
    require(text.isNotEmpty()) { "Specify a scenario file path." }
    return Path.of(text)
}

internal fun writeScenario(
    path: Path,
    run: CitySearchScenarioRun,
) {
    val bytes = run.export()
    require(bytes.size <= MAX_SCENARIO_BYTES) { "Scenario exceeds $MAX_SCENARIO_BYTES bytes; nothing was saved." }
    Files.write(path, bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
}

internal fun readScenario(
    path: Path,
    expectedHeader: String,
): List<CitySearchScenarioStep> {
    val bytes =
        Files.newInputStream(path).use { stream: InputStream ->
            val bounded: ByteArray = stream.readNBytes(MAX_SCENARIO_BYTES + 1)
            bounded
        }
    require(bytes.size <= MAX_SCENARIO_BYTES) { "Scenario exceeds $MAX_SCENARIO_BYTES bytes." }
    val lines = bytes.decodeToString(throwOnInvalidSequence = true).lineSequence().toList()
    require(lines.first() == expectedHeader) { "Unsupported scenario format or City Search definition version." }
    val commands = lines.drop(1).dropLastWhile(String::isEmpty)
    require(commands.size <= MAX_SCENARIO_STEPS) { "Scenario exceeds $MAX_SCENARIO_STEPS steps." }
    return commands.mapIndexed { index, line ->
        try {
            parseScenarioStep(line)
        } catch (error: IllegalArgumentException) {
            throw IllegalArgumentException("Line ${index + 2}: ${error.message.orEmpty()}", error)
        }
    }
}
