package actron.example.weather.app.debug

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

class OfflineObservationWireTest {
    @Test
    fun negotiationAndReadOnlyDemandRemainExactlyByteCompatible() {
        assertContentEquals(byteArrayOf(0, 0, 0, 1), OfflineObservationControlWire.encodeVersionRequest(OfflineObservationMode.Phase.version))
        assertContentEquals(byteArrayOf(0, 0, 0, 2), OfflineObservationControlWire.encodeVersionRequest(OfflineObservationMode.Display.version))
        // Incompatible versions are still decoded, so the owner can explicitly deny them.
        assertEquals(258, OfflineObservationControlWire.decodeVersionRequest(byteArrayOf(0, 0, 1, 2)))
        assertContentEquals(byteArrayOf(0), OfflineObservationControlWire.encodeAdmission(OfflineViewerAdmissionSignal.Denied))
        assertContentEquals(byteArrayOf(1), OfflineObservationControlWire.encodeAdmission(OfflineViewerAdmissionSignal.Pending))
        assertContentEquals(byteArrayOf(2), OfflineObservationControlWire.encodeAdmission(OfflineViewerAdmissionSignal.Attached))
        assertEquals(OfflineViewerAdmissionSignal.Denied, OfflineObservationControlWire.decodeAdmission(byteArrayOf(0)))
        assertEquals(OfflineViewerAdmissionSignal.Pending, OfflineObservationControlWire.decodeAdmission(byteArrayOf(1)))
        assertEquals(OfflineViewerAdmissionSignal.Attached, OfflineObservationControlWire.decodeAdmission(byteArrayOf(2)))
        assertContentEquals(byteArrayOf(1), OfflineObservationControlWire.encodeNext())
        OfflineObservationControlWire.requireNext(byteArrayOf(1))
        assertFailsWith<IllegalArgumentException> { OfflineObservationControlWire.requireNext(byteArrayOf(2)) }
        assertFailsWith<IllegalArgumentException> { OfflineObservationControlWire.requireNext(byteArrayOf(1, 1)) }
        assertFailsWith<IllegalArgumentException> { OfflineObservationControlWire.decodeAdmission(byteArrayOf(3)) }
        assertFailsWith<IllegalArgumentException> { OfflineObservationControlWire.decodeAdmission(byteArrayOf(1, 0)) }
        assertFailsWith<IllegalArgumentException> { OfflineObservationControlWire.decodeVersionRequest(byteArrayOf(0, 0, 1)) }
        assertFailsWith<IllegalArgumentException> { OfflineObservationControlWire.decodeVersionRequest(byteArrayOf(0, 0, 0, 1, 0)) }
    }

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
    fun eachPhaseKeepsItsOwnWireCode() {
        val phases =
            listOf(
                OfflineSearchPhase.Idle to 1,
                OfflineSearchPhase.QueryChanged to 2,
                OfflineSearchPhase.Debouncing to 3,
                OfflineSearchPhase.Loading to 4,
                OfflineSearchPhase.Success to 5,
                OfflineSearchPhase.Error to 6,
            )
        for ((phase, code) in phases) {
            val packet = OfflineObservationPacket.Phase(1L, phase)
            val bytes = byteArrayOf(3, 0, 0, 0, 0, 0, 0, 0, 1, code.toByte())
            assertContentEquals(bytes, OfflineObservationWire.encode(packet))
            assertEquals(packet, OfflineObservationWire.decode(bytes, OfflineObservationMode.Phase))
            assertFailsWith<IllegalArgumentException> { OfflineObservationWire.decode(bytes, OfflineObservationMode.Display) }
        }
    }

    @Test
    fun payloadBoundsApplyToBothWritersAndUntrustedHeaders() {
        val max = OfflineObservationWire.MAX_DISPLAY_BYTES
        val payload = ByteArray(max) { 0x7f }
        val encoded = OfflineObservationWire.encode(OfflineObservationPacket.Display(1L, payload))
        assertEquals(65_549, OfflineObservationWire.MAX_ENCODED_DISPLAY_BYTES)
        assertEquals(OfflineObservationWire.MAX_ENCODED_DISPLAY_BYTES, encoded.size)
        assertEquals(max, OfflineObservationWire.bodySize(encoded.copyOfRange(0, 13), OfflineObservationMode.Display))
        val received = assertIs<OfflineObservationPacket.Display>(OfflineObservationWire.decode(encoded, OfflineObservationMode.Display))
        assertContentEquals(payload, received.bytes)
        assertFailsWith<IllegalArgumentException> { OfflineObservationWire.encode(OfflineObservationPacket.Display(1L, ByteArray(0))) }
        assertFailsWith<IllegalArgumentException> {
            OfflineObservationWire.encode(
                OfflineObservationPacket.Display(1L, ByteArray(max + 1)),
            )
        }
        val zero = byteArrayOf(6, 0, 0, 0, 0, 0, 0, 0, 1, 0, 0, 0, 0)
        val negative = byteArrayOf(6, 0, 0, 0, 0, 0, 0, 0, 1, -1, -1, -1, -1)
        assertFailsWith<IllegalArgumentException> { OfflineObservationWire.bodySize(zero, OfflineObservationMode.Display) }
        assertFailsWith<IllegalArgumentException> { OfflineObservationWire.bodySize(negative, OfflineObservationMode.Display) }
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
        assertFailsWith<IllegalArgumentException> {
            OfflineObservationWire.decode(byteArrayOf(3, 0, 0, 0, 0, 0, 0, 0, 1, 7), OfflineObservationMode.Phase)
        }
    }
}
