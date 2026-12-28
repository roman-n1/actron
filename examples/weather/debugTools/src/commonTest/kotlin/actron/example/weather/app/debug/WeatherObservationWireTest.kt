package actron.example.weather.app.debug

import actron.example.weather.feature.cities.presentation.CitySearchState
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs

class WeatherObservationWireTest {
    @Test
    fun displayBytesArePortableAndStillUseTheActualRedactedRecordingCodec() {
        val frame = WeatherRecordingFrame(WeatherDisplay.Search(CitySearchState.Success("", 0, emptyList())), listOf("Success"), mapOf(6 to 1L))
        assertEquals(WeatherLiveSearchSnapshot.MAX_BYTES, OfflineObservationWire.MAX_DISPLAY_BYTES)
        val payload = WeatherLiveSearchSnapshot.encode(frame)
        val encoded = OfflineObservationWire.encode(OfflineObservationPacket.Display(2, payload))
        val header = encoded.copyOfRange(0, 13)
        assertEquals(6, header[0].toInt())
        assertEquals(payload.size, OfflineObservationWire.bodySize(header, OfflineObservationMode.Display))
        val packet = assertIs<OfflineObservationPacket.Display>(OfflineObservationWire.decode(encoded, OfflineObservationMode.Display))
        assertEquals(2L, packet.ordinal)
        assertContentEquals(payload, packet.bytes)
        assertEquals(frame, WeatherLiveSearchSnapshot.decode(packet.bytes))
    }
}
