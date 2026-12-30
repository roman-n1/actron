package actron.example.weather.app.debug

import actron.developer.session.ReadSessionControl

internal enum class OfflineObservationMode(
    val version: Int,
) {
    Phase(1),
    Display(2),
}

internal enum class OfflineSearchPhase {
    Idle,
    QueryChanged,
    Debouncing,
    Loading,
    Success,
    Error,
}

/** Connection-control codes retain the original stream protocol. No value authorizes a remote command. */
internal enum class OfflineViewerAdmissionSignal {
    Denied,
    Pending,
    Attached,
}

/** A bounded read-only observation envelope. No transport, session, socket or platform types. */
internal sealed interface OfflineObservationPacket {
    data class Phase(
        val ordinal: Long,
        val phase: OfflineSearchPhase,
    ) : OfflineObservationPacket

    class Display(
        val ordinal: Long,
        val bytes: ByteArray,
    ) : OfflineObservationPacket

    data class Drained(
        val through: Long,
    ) : OfflineObservationPacket

    data object Closed : OfflineObservationPacket
}

/** The existing v1/v2 observation byte format, independent of how a complete packet is delivered. */
internal object OfflineObservationWire {
    // The wire's independent transport bound; application codecs must enforce their own redaction and limits.
    const val MAX_DISPLAY_BYTES = 64 * 1024
    private const val PHASE = 3
    private const val DRAINED = 4
    private const val CLOSED = 5
    private const val DISPLAY = 6
    private const val ORDINAL_BYTES = 8
    private const val PHASE_BYTES = 10
    private const val DRAINED_BYTES = 9
    private const val DISPLAY_HEADER_BYTES = 13
    const val MAX_ENCODED_DISPLAY_BYTES = MAX_DISPLAY_BYTES + DISPLAY_HEADER_BYTES

    fun headerSize(
        kind: Int,
        mode: OfflineObservationMode,
    ): Int =
        when (kind) {
            PHASE -> {
                require(mode == OfflineObservationMode.Phase) { "Unexpected phase frame" }
                PHASE_BYTES
            }

            DRAINED -> {
                DRAINED_BYTES
            }

            CLOSED -> {
                1
            }

            DISPLAY -> {
                require(mode == OfflineObservationMode.Display) { "Unexpected display frame" }
                DISPLAY_HEADER_BYTES
            }

            else -> {
                throw IllegalArgumentException("Unknown synthetic viewer frame")
            }
        }

    /** Stream adapters read this bounded header first and validate the body size before allocation. */
    fun bodySize(
        header: ByteArray,
        mode: OfflineObservationMode,
    ): Int {
        require(header.isNotEmpty()) { "Missing observation header" }
        val kind = header[0].unsigned()
        require(header.size == headerSize(kind, mode)) { "Invalid observation header" }
        if (kind != DISPLAY) return 0
        val size = readInt(header, 9)
        require(size in 1..MAX_DISPLAY_BYTES) { "Invalid display frame size" }
        return size
    }

    fun encode(packet: OfflineObservationPacket): ByteArray =
        when (packet) {
            is OfflineObservationPacket.Phase -> {
                header(PHASE, packet.ordinal, PHASE_BYTES).also { it[9] = phaseCode(packet.phase).toByte() }
            }

            is OfflineObservationPacket.Display -> {
                require(packet.bytes.size in 1..MAX_DISPLAY_BYTES) { "Invalid display frame size" }
                val prefix = header(DISPLAY, packet.ordinal, DISPLAY_HEADER_BYTES)
                writeInt(prefix, 9, packet.bytes.size)
                prefix + packet.bytes
            }

            is OfflineObservationPacket.Drained -> {
                header(DRAINED, packet.through, DRAINED_BYTES)
            }

            OfflineObservationPacket.Closed -> {
                byteArrayOf(CLOSED.toByte())
            }
        }

    fun decode(
        frame: ByteArray,
        mode: OfflineObservationMode,
    ): OfflineObservationPacket {
        require(frame.isNotEmpty()) { "Missing observation frame" }
        val kind = frame[0].unsigned()
        val headerSize = headerSize(kind, mode)
        require(frame.size >= headerSize) { "Truncated observation header" }
        val bodySize = bodySize(frame.copyOfRange(0, headerSize), mode)
        require(frame.size == headerSize + bodySize) { "Invalid observation body length" }
        return when (kind) {
            PHASE -> {
                OfflineObservationPacket.Phase(readLong(frame, 1), readPhase(frame[9].unsigned()))
            }

            DISPLAY -> {
                OfflineObservationPacket.Display(readLong(frame, 1), frame.copyOfRange(headerSize, frame.size))
            }

            DRAINED -> {
                OfflineObservationPacket.Drained(readLong(frame, 1))
            }

            CLOSED -> {
                OfflineObservationPacket.Closed
            }

            else -> {
                throw IllegalArgumentException("Unknown synthetic viewer frame")
            }
        }
    }

    private fun phaseCode(phase: OfflineSearchPhase): Int =
        when (phase) {
            OfflineSearchPhase.Idle -> 1
            OfflineSearchPhase.QueryChanged -> 2
            OfflineSearchPhase.Debouncing -> 3
            OfflineSearchPhase.Loading -> 4
            OfflineSearchPhase.Success -> 5
            OfflineSearchPhase.Error -> 6
        }

    private fun readPhase(code: Int): OfflineSearchPhase =
        when (code) {
            1 -> OfflineSearchPhase.Idle
            2 -> OfflineSearchPhase.QueryChanged
            3 -> OfflineSearchPhase.Debouncing
            4 -> OfflineSearchPhase.Loading
            5 -> OfflineSearchPhase.Success
            6 -> OfflineSearchPhase.Error
            else -> throw IllegalArgumentException("Unknown synthetic phase")
        }

    private fun header(
        kind: Int,
        ordinal: Long,
        size: Int,
    ): ByteArray =
        ByteArray(size).also { bytes ->
            bytes[0] = kind.toByte()
            repeat(ORDINAL_BYTES) { index -> bytes[1 + index] = (ordinal ushr ((ORDINAL_BYTES - 1 - index) * 8)).toByte() }
        }

    private fun readLong(
        bytes: ByteArray,
        offset: Int,
    ): Long {
        var value = 0L
        repeat(ORDINAL_BYTES) { index -> value = (value shl 8) or bytes[offset + index].unsigned().toLong() }
        return value
    }
}

/** Admission and demand bytes are separate from observation envelope framing. */
internal object OfflineObservationControlWire {
    const val VERSION_REQUEST_BYTES = ReadSessionControl.VERSION_REQUEST_BYTES
    const val NEXT_CODE = ReadSessionControl.NEXT_CODE
    const val DENIED_CODE = ReadSessionControl.DENIED_CODE
    const val PENDING_CODE = ReadSessionControl.PENDING_CODE
    const val ATTACHED_CODE = ReadSessionControl.ATTACHED_CODE

    fun encodeVersionRequest(version: Int): ByteArray = ReadSessionControl.encodeVersion(version)

    fun decodeVersionRequest(frame: ByteArray): Int {
        require(frame.size == VERSION_REQUEST_BYTES) { "Invalid viewer version request" }
        return ReadSessionControl.decodeVersion(frame)
    }

    fun encodeAdmission(signal: OfflineViewerAdmissionSignal): ByteArray =
        byteArrayOf(
            when (signal) {
                OfflineViewerAdmissionSignal.Denied -> DENIED_CODE
                OfflineViewerAdmissionSignal.Pending -> PENDING_CODE
                OfflineViewerAdmissionSignal.Attached -> ATTACHED_CODE
            }.toByte(),
        )

    fun decodeAdmission(frame: ByteArray): OfflineViewerAdmissionSignal {
        require(frame.size == 1) { "Invalid viewer admission response" }
        return when (frame[0].unsigned()) {
            DENIED_CODE -> OfflineViewerAdmissionSignal.Denied
            PENDING_CODE -> OfflineViewerAdmissionSignal.Pending
            ATTACHED_CODE -> OfflineViewerAdmissionSignal.Attached
            else -> throw IllegalArgumentException("Invalid viewer admission response")
        }
    }

    fun encodeNext(): ByteArray = ReadSessionControl.next()

    fun requireNext(frame: ByteArray) {
        require(ReadSessionControl.validNext(frame)) { "Invalid viewer demand" }
    }
}

private fun readInt(
    bytes: ByteArray,
    offset: Int,
): Int {
    var value = 0
    repeat(4) { index -> value = (value shl 8) or bytes[offset + index].unsigned() }
    return value
}

private fun writeInt(
    bytes: ByteArray,
    offset: Int,
    value: Int,
) {
    repeat(4) { index -> bytes[offset + index] = (value ushr ((3 - index) * 8)).toByte() }
}

private fun Byte.unsigned(): Int = toInt() and 0xff
