package actron.example.weather

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

class GeneratedRecordedSearchSourceTest {
    @Test
    fun kotlinExportMatchesTheSourceCompiledByThisBuild() {
        val generated =
            exportRecordedSearchRange(recordedLateSearchExample(), lateResultFixture(acceptsStale = true), 4, 7, ::lateLondonResult)
        val compiled = File("src/commonTest/kotlin/actron/example/weather/GeneratedRecordedSearchRange.kt").readText()
        assertEquals(compiled.replace("\r\n", "\n"), generated.kotlinSource)
    }
}
