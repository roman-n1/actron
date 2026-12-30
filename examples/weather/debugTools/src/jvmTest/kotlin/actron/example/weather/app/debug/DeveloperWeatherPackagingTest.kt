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
        val namesToCheck =
            listOf(
                "actron.example.weather.app.debug.DeveloperWeatherReceiver",
                "actron.example.weather.app.debug.DeveloperWeatherInspectorKt",
                "actron.example.weather.app.debug.OfflineWeatherDemoInspector",
                "actron.example.weather.app.debug.OfflineWeatherDemoSession",
                "actron.example.weather.app.debug.OfflineCitySearchRun",
                "actron.example.weather.app.debug.OfflineTypedExportFlow",
                "actron.example.weather.app.debug.OfflineTypedExportAcceptance",
                "actron.example.weather.app.debug.OfflineWeatherViewerRouter",
                "actron.example.weather.app.debug.OfflineWeatherObservationPipe",
                "actron.example.weather.app.debug.OfflineWeatherObservationView",
                "actron.example.weather.app.debug.OfflineObservationWire",
                "actron.example.weather.app.debug.OfflineObservationControlWire",
                "actron.example.weather.app.debug.OfflineWeatherMessageSessionKt",
                "actron.developer.session.ReadOnlyMessageSession",
                "actron.developer.session.ReadSessionControl",
                "actron.developer.session.ProtectedReadStream",
                "actron.developer.session.ReadSessionReply",
                "actron.developer.session.ReadSessionConsent",
                "actron.developer.session.ReadOwnerDecision",
                "actron.example.weather.app.debug.WeatherBrowserControlFixture",
                "actron.example.weather.app.debug.ProtectedOfflineWeatherViewer",
                "actron.example.weather.app.debug.ProtectedOfflineWeatherDemoInspector",
                "actron.example.weather.app.debug.ProtectedOfflineWeatherDemoPeer",
                "actron.example.weather.app.debug.OfflineDeviceViewerIdentityKt",
                "actron.example.weather.app.debug.OfflineDeviceViewerIdentity",
                "actron.example.weather.app.debug.ProtectedOwnerConsent",
                "actron.developer.session.DisposableReadSessionIdentities",
                "actron.example.weather.app.debug.WeatherMcpFixtureExport",
                "actron.example.weather.app.debug.WeatherLiveMcpFixture",
                "actron.developer.inspector.PrivateMcpReadBridge",
                "actron.example.weather.app.debug.ProtectedWeatherMcpReadSource",
                "actron.developer.inspector.LiveDisplayWindow",
                "actron.developer.inspector.OwnerApprovedMetadataAttachment",
                "actron.developer.inspector.OwnerApprovedMetadataGroup",
                "actron.developer.inspector.MetadataGroupWire",
                "actron.example.weather.app.debug.McpCausalDecisionFixture",
                "actron.example.weather.app.debug.WeatherDeveloperReplayHost",
                "actron.example.weather.app.debug.WeatherDeveloperReplayExport",
                "actron.developer.replay.DeveloperReplayRegistry",
            )
        for (name in namesToCheck) {
            Class.forName(name)
        }
        val classes = namesToCheck.map { it.replace('.', '/') + ".class" }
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
}
