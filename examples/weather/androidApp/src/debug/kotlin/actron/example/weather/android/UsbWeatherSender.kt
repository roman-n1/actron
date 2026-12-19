package actron.example.weather.android

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.coroutines.resume
import kotlin.io.encoding.Base64
import kotlin.time.Duration.Companion.seconds

internal enum class UsbWeatherWrite {
    InvalidCode,
    InvalidSize,
    Unavailable,

    /** Socket write finished. This is not a receiver acknowledgment or display confirmation. */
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
        withContext(Dispatchers.IO) { writeOnce(port, proof, frozenRecording) }
    } ?: UsbWeatherWrite.Unavailable
}

private suspend fun writeOnce(
    port: Int,
    proof: ByteArray,
    bytes: ByteArray,
): UsbWeatherWrite =
    suspendCancellableCoroutine { continuation ->
        val socket = Socket()
        continuation.invokeOnCancellation { runCatching { socket.close() } }
        val result =
            try {
                socket.use {
                    val loopback: InetAddress = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
                    socket.connect(InetSocketAddress(loopback, port), 2_000)
                    val output = DataOutputStream(socket.getOutputStream())
                    output.write(proof)
                    output.writeInt(bytes.size)
                    output.write(bytes)
                    output.flush()
                    socket.shutdownOutput()
                }
                UsbWeatherWrite.Written
            } catch (_: IOException) {
                UsbWeatherWrite.Unavailable
            }
        continuation.resume(result)
    }
