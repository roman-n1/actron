package actron.ide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

class CitySearchSourcePreviewTest {
    @Test
    fun onlyTheExactWeatherSourceFindsTheExistingExport() {
        val root = checkNotNull(createTempDirectory("actron-preview-").toFile())
        try {
            val source = below(root, "examples/weather/shared/src/commonMain/kotlin/actron/example/weather/feature/cities/presentation/CitySearchMachine.kt")
            val other = below(root, "another/CitySearchMachine.kt")
            val output = "examples/weather/debugTools/build/city-search-preview/city-search.actron.json"
            assertFalse(withCitySearchPreviewPath(root, source) { error("Missing export must not be used") })
            val model = below(root, output)
            assertFalse(withCitySearchPreviewPath(root, other) { error("Only the designated source should match") })
            assertTrue(withCitySearchPreviewPath(root, source) { assertEquals(model.canonicalPath, it.canonicalPath) })
        } finally {
            root.deleteRecursively()
        }
    }

    private fun below(
        root: File,
        path: String,
    ): File =
        File(root, path).apply {
            checkNotNull(parentFile).mkdirs()
            writeText("fixture")
        }
}
