package actron.example.weather.app.debug

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

class OfflineObservationWireTest {
    @Test
    fun phaseAndWatermarkRemainByteCompatibleAndExactBeyondJavaScriptIntegerRange() {
        val ordinal = 9_007_199_254_740_993L
        val phase = OfflineObservationPacket.Phase(ordinal, OfflineSearchPhase.Loading)
        val expected = byteArrayOf(3, 0, 32, 0, 0, 0, 0, 0, 1, 4)
        assertContentEquals(expected, OfflineObservationWire.encode(phase))
        assertEquals(phase, OfflineObservationWire.decode(expected, OfflineObservationMode.Phase))
        val drained = OfflineObservationPacket.Drained(ordinal + 1)
        assertContentEquals(byteArrayOf(4, 0, 32, 0, 0, 0, 0, 0, 2), OfflineObservationWire.encode(drained))
        assertEquals(drained, OfflineObservationWire.decode(OfflineObservationWire.encode(drained), OfflineObservationMode.Display))
        assertContentEquals(byteArrayOf(5), OfflineObservationWire.encode(OfflineObservationPacket.Closed))
        assertEquals(OfflineObservationPacket.Closed, OfflineObservationWire.decode(byteArrayOf(5), OfflineObservationMode.Display))
    }

    @Test
    fun displayEnvelopePreservesTheOrdinalAndOpaquePayloadBytes() {
        val ordinal = 9_007_199_254_740_993L
        val payload = byteArrayOf(17, 18, -1)
        val encoded = OfflineObservationWire.encode(OfflineObservationPacket.Display(ordinal, payload))
        assertContentEquals(byteArrayOf(6, 0, 32, 0, 0, 0, 0, 0, 1, 0, 0, 0, 3, 17, 18, -1), encoded)
        assertEquals(3, OfflineObservationWire.bodySize(encoded.copyOfRange(0, 13), OfflineObservationMode.Display))
        val received = assertIs<OfflineObservationPacket.Display>(OfflineObservationWire.decode(encoded, OfflineObservationMode.Display))
        assertEquals(ordinal, received.ordinal)
        assertContentEquals(payload, received.bytes)
    }

    @Test
    fun invalidVersionLengthAndTrailingBytesAreRejectedBeforePayloadAllocation() {
        val valid = OfflineObservationWire.encode(OfflineObservationPacket.Display(1, byteArrayOf(17)))
        assertFailsWith<IllegalArgumentException> { OfflineObservationWire.decode(valid, OfflineObservationMode.Phase) }
        assertFailsWith<IllegalArgumentException> { OfflineObservationWire.decode(valid.copyOf(12), OfflineObservationMode.Display) }
        assertFailsWith<IllegalArgumentException> { OfflineObservationWire.decode(valid.copyOf(13), OfflineObservationMode.Display) }
        assertFailsWith<IllegalArgumentException> { OfflineObservationWire.decode(valid + byteArrayOf(0), OfflineObservationMode.Display) }
        val oversized = byteArrayOf(6, 0, 0, 0, 0, 0, 0, 0, 1, 0, 1, 0, 1)
        assertFailsWith<IllegalArgumentException> { OfflineObservationWire.bodySize(oversized, OfflineObservationMode.Display) }
        assertFailsWith<IllegalArgumentException> { OfflineObservationWire.bodySize(oversized, OfflineObservationMode.Phase) }
        assertFailsWith<IllegalArgumentException> { OfflineObservationWire.decode(byteArrayOf(5, 0), OfflineObservationMode.Display) }
        assertFailsWith<IllegalArgumentException> { OfflineObservationWire.decode(byteArrayOf(99), OfflineObservationMode.Display) }
        assertFailsWith<IllegalArgumentException> { OfflineObservationWire.decode(byteArrayOf(3, 0, 0, 0, 0, 0, 0, 0, 1, 7), OfflineObservationMode.Phase) }
    }
}
