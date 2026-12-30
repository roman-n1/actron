package actron.example.weather

import actron.example.weather.app.debug.MAX_REMOTE_WEATHER_BYTES
import actron.example.weather.app.debug.MAX_REMOTE_WEATHER_ENTRIES
import actron.example.weather.app.debug.RemoteWeatherFrame
import actron.example.weather.app.debug.RemoteWeatherGrant
import actron.example.weather.app.debug.WeatherDisplay
import actron.example.weather.app.debug.WeatherRecording
import actron.example.weather.app.debug.WeatherShareLevel
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.TestTimeSource

class RemoteWeatherFrameTest {
    @Test
    fun aLocalDiagnosticPrivacyProfileNeverWeakensTheProtectedReceiver() {
        val raw = faultyWeatherPrivacyRecording()
        for (level in listOf(WeatherShareLevel.HiddenCities, WeatherShareLevel.CityAliases, WeatherShareLevel.RetainCityNames)) {
            val file = WeatherRecording.prepareShare(raw, level).bytes()
            // The local codec accepts it, but the protected receiver still requires the strict projection.
            assertEquals(raw.entries.size, WeatherRecording.import(file).entries.size)
            assertEquals(RemoteWeatherFrame.Rejected.NotRedacted, readRemoteWeatherFrame(stream(file)))
        }
        assertIs<RemoteWeatherFrame.Accepted>(readRemoteWeatherFrame(stream(WeatherRecording.prepareShare(raw).bytes())))
    }

    @Test
    fun acceptsTheSameRedactedRecordingInCompactAndPreviewJson() {
        val raw = WeatherRecording.snapshot(recordingHistory())
        val pretty = WeatherRecording.prepareShare(raw).bytes()
        val expected = WeatherRecording.import(pretty)
        val compact = WeatherRecording.codec.encode(expected)
        assertTrue(pretty.size > compact.size)
        for (bytes in listOf(pretty, compact)) {
            val result = assertIs<RemoteWeatherFrame.Accepted>(readRemoteWeatherFrame(stream(bytes)))
            assertEquals(expected, result.recording)
            assertEquals(
                raw.entries
                    .first()
                    .snapshot.active
                    .toSet(),
                result.recording.entries
                    .first()
                    .snapshot.active
                    .toSet(),
            )
        }
    }

    @Test
    fun aValidLegacyDisplayArchiveOpensLocallyButDoesNotPassTheRemoteGate() {
        val raw = WeatherRecording.export(recordingHistory())
        val local = WeatherRecording.import(raw)
        assertEquals(
            "Москва",
            assertIs<WeatherDisplay.Search>(
                local.entries
                    .first()
                    .snapshot.screen,
            ).state.query,
        )
        assertEquals(RemoteWeatherFrame.Rejected.NotRedacted, readRemoteWeatherFrame(stream(raw)))
    }

    @Test
    fun rejectsOverLimitBeforeReadingTheBodyAndRejectsShortFrames() {
        for (size in listOf(Int.MIN_VALUE, 0, MAX_REMOTE_WEATHER_BYTES + 1, Int.MAX_VALUE)) {
            val input = stream(byteArrayOf(42), declaredSize = size)
            assertEquals(RemoteWeatherFrame.Rejected.Size, readRemoteWeatherFrame(input))
            assertEquals(1, input.available())
        }
        assertEquals(RemoteWeatherFrame.Rejected.Incomplete, readRemoteWeatherFrame(ByteArrayInputStream(byteArrayOf(0))))
        assertEquals(RemoteWeatherFrame.Rejected.Incomplete, readRemoteWeatherFrame(stream(byteArrayOf(42), declaredSize = 2)))
        assertEquals(RemoteWeatherFrame.Rejected.Invalid, readRemoteWeatherFrame(stream("{}".encodeToByteArray())))
    }

    @Test
    fun remoteEntryCapIsTighterThanTheValidFileCodec() {
        val source = WeatherRecording.snapshot(recordingHistory())
        val first = source.entries.first()
        val entries =
            List(MAX_REMOTE_WEATHER_ENTRIES + 1) { index ->
                first.copy(id = index.toLong() + 1, at = Instant.fromEpochMilliseconds(index.toLong()).toString())
            }
        val safe = WeatherRecording.import(WeatherRecording.prepareShare(source.copy(entries = entries)).bytes())
        val compact = WeatherRecording.codec.encode(safe)
        assertTrue(compact.size <= MAX_REMOTE_WEATHER_BYTES)
        assertEquals(RemoteWeatherFrame.Rejected.Size, readRemoteWeatherFrame(stream(compact)))
    }

    @Test
    fun invalidOrExpiredProofLeavesEveryFrameByteUnread() {
        val safe = WeatherRecording.prepareShare(WeatherRecording.snapshot(recordingHistory())).bytes()
        val clock = TestTimeSource()
        val issued = RemoteWeatherGrant.issue(clock, 1.seconds)
        val invalid = issued.copyProof().also { it[0] = it[0].inc() }
        val untouched = stream(safe)
        val size = untouched.available()
        assertEquals(RemoteWeatherFrame.Rejected.Denied, issued.receiver.receive(invalid, untouched))
        assertEquals(size, untouched.available())
        clock += 1.seconds
        assertEquals(RemoteWeatherFrame.Rejected.Denied, issued.receiver.receive(issued.copyProof(), untouched))
        assertEquals(size, untouched.available())
    }

    @Test
    fun validProofIsSingleUseEvenWhenTheFrameIsTruncated() {
        val issued = RemoteWeatherGrant.issue()
        val proof = issued.copyProof()
        val broken = stream(byteArrayOf(42), declaredSize = 2)
        assertEquals(RemoteWeatherFrame.Rejected.Incomplete, issued.receiver.receive(proof, broken))
        val next = stream(byteArrayOf(42))
        assertEquals(RemoteWeatherFrame.Rejected.Denied, issued.receiver.receive(proof, next))
        assertEquals(5, next.available())
    }

    @Test
    fun revokingAnUnclaimedGrantDoesNotReadFromThePeer() {
        val issued = RemoteWeatherGrant.issue()
        issued.receiver.revoke()
        val next = stream(byteArrayOf(42))
        assertEquals(RemoteWeatherFrame.Rejected.Denied, issued.receiver.receive(issued.copyProof(), next))
        assertEquals(5, next.available())
    }

    private fun readRemoteWeatherFrame(source: ByteArrayInputStream): RemoteWeatherFrame {
        val issued = RemoteWeatherGrant.issue()
        return issued.receiver.receive(issued.copyProof(), source)
    }

    private fun stream(
        body: ByteArray,
        declaredSize: Int = body.size,
    ): ByteArrayInputStream {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use {
            it.writeInt(declaredSize)
            it.write(body)
        }
        return ByteArrayInputStream(bytes.toByteArray())
    }
}
