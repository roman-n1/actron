package actron.example.weather.app.debug

import java.util.Enumeration
import java.util.jar.JarEntry
import java.util.jar.JarFile
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DeveloperWeatherPackagingTest {
    @Test
    fun developerClassesAreLoadableButAbsentFromTheRegularDebugToolsJar() {
        val listener: Class<*> = DeveloperWeatherReceiver::class.java
        val launcher: Class<*> = Class.forName("actron.example.weather.app.debug.DeveloperWeatherInspectorKt")
        val classes = listOf(listener, launcher).map(::classEntry)
        val artifact = requireNotNull(System.getProperty("actron.weather.debugJar"))
        JarFile(artifact).use { jar ->
            val entries: Enumeration<JarEntry> = jar.entries()
            val names = mutableSetOf<String>()
            while (entries.hasMoreElements()) {
                val entry: JarEntry = entries.nextElement()
                val name: String = entry.name
                names += name
            }
            assertTrue("actron/example/weather/app/debug/RemoteWeatherFrame.class" in names)
            assertFalse(classes.any { it in names })
        }
    }

    private fun classEntry(type: Class<*>): String {
        val name: String = type.name
        return name.replace('.', '/') + ".class"
    }
}
