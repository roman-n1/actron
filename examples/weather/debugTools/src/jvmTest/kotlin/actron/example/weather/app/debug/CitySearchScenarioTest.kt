package actron.example.weather.app.debug

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class CitySearchScenarioTest {
    @Test
    fun savedScenarioReplaysOnlyTheRetainedPathIncludingIgnoredInputs() {
        val directory: Path = Files.createTempDirectory("weather-scenario")
        val file: Path = directory.resolve("city search.txt")
        try {
            val console = CitySearchConsole()
            val london = console.execute("query London")
            val waiting = console.execute("tick 349")
            assertContains(console.execute("next"), "+350ms [Loading]")
            assertContains(console.execute("back"), "+349ms [Debouncing]")
            val paris = console.execute("query Paris")
            val loading = console.execute("next")
            val stale = console.execute("result 1")
            val current = console.execute("result 2")
            assertContains(stale, "decision: ignored")
            assertContains(current, "+699ms [Success]")
            console.execute("save $file")

            val script: String = Files.readString(file)
            assertFalse(script.lineSequence().any { it == "tick 1" })
            assertContains(script, "tick 350")
            assertContains(script, "result 1")
            val expected = listOf(london, waiting, paris, loading, stale, current).joinToString("\n")
            val replay = CitySearchConsole()
            assertContains(replay.execute("replay $file"), expected)
            assertContains(CitySearchConsole().execute("replay $file"), expected)
            assertEquals(console.execute("show"), replay.execute("show"))
            assertContains(replay.execute("back"), "+699ms [Loading]")
        } finally {
            Files.deleteIfExists(file)
            Files.deleteIfExists(directory)
        }
    }

    @Test
    fun invalidScenarioDoesNotChangeTheActiveSession() {
        val file: Path = Files.createTempFile("weather-scenario", ".txt")
        try {
            Files.writeString(file, "${CitySearchConsole().scenarioHeader}\nquery London\nreset\n")
            val console = CitySearchConsole()
            console.execute("query Paris")
            val before = console.execute("show")
            val error = assertFailsWith<IllegalArgumentException> { console.execute("replay $file") }
            assertContains(error.message.orEmpty(), "Line 3")
            assertEquals(before, console.execute("show"))
        } finally {
            Files.deleteIfExists(file)
        }
    }

    @Test
    fun overflowRefusesExportWithoutWritingAnIncompleteScript() {
        val directory: Path = Files.createTempDirectory("weather-scenario")
        val file: Path = directory.resolve("overflow.txt")
        try {
            val console = CitySearchConsole()
            repeat(513) { console.execute("tick 0") }
            val error = assertFailsWith<IllegalArgumentException> { console.execute("save $file") }
            assertContains(error.message.orEmpty(), "exceeds 512")
            assertFalse(Files.exists(file))
            console.execute("back")
            console.execute("save $file")
            assertEquals(513, Files.readAllLines(file).size)
        } finally {
            Files.deleteIfExists(file)
            Files.deleteIfExists(directory)
        }
    }
}
