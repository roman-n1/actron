package actron.example.weather.app.debug

import java.util.jar.JarFile
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DeveloperWeatherPackagingTest {
    @Test
    fun developerClassesAreLoadableButAbsentFromTheRegularDebugToolsJar() {
        val listener = DeveloperWeatherReceiver::class.java
        val launcher = Class.forName("actron.example.weather.app.debug.DeveloperWeatherInspectorKt")
        val classes = listOf(listener, launcher).map { it.name.replace('.', '/') + ".class" }
        val artifact = requireNotNull(System.getProperty("actron.weather.debugJar"))
        JarFile(artifact).use { jar ->
            val names =
                jar
                    .entries()
                    .asSequence()
                    .map { it.name }
                    .toSet()
            assertTrue("actron/example/weather/app/debug/RemoteWeatherFrame.class" in names)
            assertFalse(classes.any { it in names })
        }
    }
}
