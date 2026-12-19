package actron.example.weather.android

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.SocketChannel
import kotlin.io.encoding.Base64
import kotlin.time.Duration.Companion.seconds

internal enum class UsbWeatherWrite {
    InvalidCode,
    InvalidSize,
    Unavailable,

    /** Socket write and peer close finished. This is not a receiver acknowledgment or display confirmation. */
    Written,
}

private const val MAX_RECORDING_BYTES = 512 * 1024
private const val PROOF_BYTES = 32
private val pairingFormat = Regex("aw1:([1-9][0-9]{0,4}):([A-Za-z0-9_-]{43})")

/** Writes only the already-confirmed redacted bytes supplied by the preview owner. */
internal suspend fun writeUsbWeather(
    pairingCode: String,
    frozenRecording: ByteArray,
): UsbWeatherWrite {
    if (frozenRecording.size !in 1..MAX_RECORDING_BYTES) return UsbWeatherWrite.InvalidSize
    if (pairingCode.length !in 49..53) return UsbWeatherWrite.InvalidCode
    val match = pairingFormat.matchEntire(pairingCode) ?: return UsbWeatherWrite.InvalidCode
    val port = match.groupValues[1].toInt()
    if (port !in 1..65_535) return UsbWeatherWrite.InvalidCode
    val encoded = match.groupValues[2]
    val proof =
        try {
            Base64.UrlSafe.decode("$encoded=")
        } catch (_: IllegalArgumentException) {
            return UsbWeatherWrite.InvalidCode
        }
    if (proof.size != PROOF_BYTES || Base64.UrlSafe.encode(proof).trimEnd('=') != encoded) return UsbWeatherWrite.InvalidCode
    return withTimeoutOrNull(8.seconds) {
        runInterruptible(Dispatchers.IO) { writeOnce(port, proof, frozenRecording) }
    } ?: UsbWeatherWrite.Unavailable
}

private fun writeOnce(
    port: Int,
    proof: ByteArray,
    bytes: ByteArray,
): UsbWeatherWrite =
    try {
        val socket: SocketChannel = SocketChannel.open()
        socket.use {
            val loopback: InetAddress = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
            socket.connect(InetSocketAddress(loopback, port))
            val frame: ByteBuffer = ByteBuffer.allocate(proof.size + Int.SIZE_BYTES + bytes.size)
            frame.put(proof)
            frame.putInt(bytes.size)
            frame.put(bytes)
            val outgoing: ByteBuffer = ByteBuffer.wrap(frame.array())
            while (outgoing.hasRemaining()) socket.write(outgoing)
            // adb reverse can still be forwarding bytes after the local write returns.
            // Keep the connection alive until the length-prefixed reader closes its side.
            // EOF doesn't say whether the receiver accepted or displayed the recording.
            if (socket.read(ByteBuffer.allocate(1)) == -1) UsbWeatherWrite.Written else UsbWeatherWrite.Unavailable
        }
    } catch (_: IOException) {
        UsbWeatherWrite.Unavailable
    }
