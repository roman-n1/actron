package actron.example.weather.app.debug

import actron.timetravel.HistoryRecording
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.security.SecureRandom
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

internal const val MAX_REMOTE_WEATHER_BYTES = 512 * 1024
internal const val MAX_REMOTE_WEATHER_ENTRIES = 512
internal const val REMOTE_WEATHER_PROOF_BYTES = 32

internal sealed interface RemoteWeatherFrame {
    data class Accepted(
        val recording: HistoryRecording<WeatherRecordingFrame>,
    ) : RemoteWeatherFrame

    enum class Rejected : RemoteWeatherFrame {
        Denied,
        Size,
        Incomplete,
        Invalid,
        NotRedacted,
    }
}

/**
 * A developer-approved one-shot grant, kept in memory only. The caller must use
 * an already authorized USB/loopback channel and enforce an I/O deadline.
 */
internal class RemoteWeatherGrant private constructor(
    private val digest: ByteArray,
    private val expires: TimeMark,
) {
    private var consumed = false

    class Issued internal constructor(
        private val proof: ByteArray,
        val receiver: RemoteWeatherGrant,
    ) {
        fun copyProof(): ByteArray = proof.copyOf()
    }

    companion object {
        fun issue(
            clock: TimeSource = TimeSource.Monotonic,
            lifetime: Duration = 90.seconds,
        ): Issued {
            require(lifetime > Duration.ZERO && lifetime <= 5.minutes) { "Invalid receive grant lifetime" }
            val proof = ByteArray(REMOTE_WEATHER_PROOF_BYTES).also(SecureRandom()::nextBytes)
            return Issued(proof, RemoteWeatherGrant(proof.sha256(), clock.markNow() + lifetime))
        }
    }

    /** Cancellation and a successful claim are serialized; stream I/O is outside the lock. */
    @Synchronized
    fun revoke() {
        consumed = true
    }

    fun receive(
        proof: ByteArray,
        source: InputStream,
    ): RemoteWeatherFrame = if (claim(proof)) readRemoteWeatherFrame(source) else RemoteWeatherFrame.Rejected.Denied

    @Synchronized
    private fun claim(proof: ByteArray): Boolean {
        if (consumed || expires.hasPassedNow() || proof.size != REMOTE_WEATHER_PROOF_BYTES) return false
        if (!MessageDigest.isEqual(digest, proof.sha256())) return false
        consumed = true
        return true
    }
}

private fun ByteArray.sha256(): ByteArray = MessageDigest.getInstance("SHA-256").digest(this)

/**
 * Decodes one length-prefixed display snapshot after the host authenticates the
 * peer. The session owns input timeout and close; this reader owns neither a
 * connection nor a viewer. Rejections never expose received data or exception text.
 */
private fun readRemoteWeatherFrame(source: InputStream): RemoteWeatherFrame {
    val input = DataInputStream(source)
    val size =
        try {
            input.readInt()
        } catch (_: IOException) {
            return RemoteWeatherFrame.Rejected.Incomplete
        }
    if (size !in 1..MAX_REMOTE_WEATHER_BYTES) return RemoteWeatherFrame.Rejected.Size
    val bytes = ByteArray(size)
    try {
        input.readFully(bytes)
    } catch (_: IOException) {
        return RemoteWeatherFrame.Rejected.Incomplete
    }
    return try {
        val decoded = WeatherRecording.import(bytes)
        if (decoded.entries.size > MAX_REMOTE_WEATHER_ENTRIES) return RemoteWeatherFrame.Rejected.Size
        val projection = projectWeatherForShare(decoded)
        // A valid older local archive has the same schema; schema alone is not a privacy boundary.
        if (decoded == projection) RemoteWeatherFrame.Accepted(projection) else RemoteWeatherFrame.Rejected.NotRedacted
    } catch (_: IllegalArgumentException) {
        RemoteWeatherFrame.Rejected.Invalid
    }
}
