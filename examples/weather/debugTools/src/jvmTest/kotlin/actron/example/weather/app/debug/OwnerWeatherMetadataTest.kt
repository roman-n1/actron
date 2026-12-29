package actron.example.weather.app.debug

import actron.developer.inspector.InspectorMetadataRead
import actron.example.weather.feature.cities.presentation.CitySearchState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals

class OwnerWeatherMetadataTest {
    @Test
    fun directExistingInspectorOwnerCapabilityCannotSurviveReplacementOrRevocation() {
        val router = OfflineWeatherViewerRouter(OfflineObservationMode.Display)
        val frame = WeatherRecordingFrame(WeatherDisplay.Search(CitySearchState.Loading("", 0)), listOf("Loading"), mapOf(4 to 1L))
        router.observe(OfflineObservationPayload.Display(frame))
        val firstRequest = assertIs<OfflineViewerRequestResult.Pending>(router.requestAttach(OfflineObservationMode.Display.version)).request
        val firstKey = assertIs<OfflineViewerAttachResult.Attached>(router.allow(firstRequest)).key
        ownerApprovedWeatherMetadata(router, firstKey).use { first ->
            val firstView = assertIs<InspectorMetadataRead.Attached>(first.read())
            assertEquals(listOf("Loading"), firstView.frames.single().active)
            val secondRequest = assertIs<OfflineViewerRequestResult.Pending>(router.requestAttach(OfflineObservationMode.Display.version)).request
            // Pending request cannot displace the existing viewer.
            assertIs<InspectorMetadataRead.Attached>(first.read())
            val secondKey = assertIs<OfflineViewerAttachResult.Attached>(router.allow(secondRequest)).key
            ownerApprovedWeatherMetadata(router, secondKey).use { second ->
                assertEquals(InspectorMetadataRead.Closed, first.read())
                val secondView = assertIs<InspectorMetadataRead.Attached>(second.read())
                assertNotEquals(firstView.definition.instance, secondView.definition.instance)
                assertEquals(listOf(1L), secondView.frames.map { it.ordinal })
                router.close()
                assertEquals(InspectorMetadataRead.Closed, second.read())
            }
        }
    }
}
