package actron.example.weather.app.debug

import actron.example.weather.recordingHistory
import java.io.DataOutputStream
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Duration.Companion.seconds

class DeveloperWeatherReceiverTest {
    @Test
    fun receivesOnlyOneRedactedLoopbackRecording() {
        val raw = WeatherRecording.snapshot(recordingHistory())
        val safe = WeatherRecording.prepareShare(raw).bytes()
        DeveloperWeatherReceiver.open(5.seconds).use { receiver ->
            val worker = FutureTask<Unit> { receiver.receive() }.also { Thread(it).start() }
            send(receiver, safe)
            worker.get(5, TimeUnit.SECONDS)
            val result = assertIs<RemoteWeatherFrame.Accepted>(receiver.take())
            assertEquals(WeatherRecording.import(safe), result.recording)
            assertEquals(RemoteWeatherFrame.Rejected.Denied, receiver.take())
        }
    }

    @Test
    fun closingBeforeConsumptionDiscardsAnAlreadyReceivedRecording() {
        val safe = WeatherRecording.prepareShare(WeatherRecording.snapshot(recordingHistory())).bytes()
        DeveloperWeatherReceiver.open(5.seconds).use { receiver ->
            val worker = FutureTask<Unit> { receiver.receive() }.also { Thread(it).start() }
            send(receiver, safe)
            worker.get(5, TimeUnit.SECONDS)
            receiver.close()
            assertEquals(RemoteWeatherFrame.Rejected.Denied, receiver.take())
        }
    }

    @Test
    fun rawLocalRecordingDoesNotBecomeAViewerResult() {
        val raw = WeatherRecording.export(recordingHistory())
        DeveloperWeatherReceiver.open(5.seconds).use { receiver ->
            val worker = FutureTask<Unit> { receiver.receive() }.also { Thread(it).start() }
            send(receiver, raw)
            worker.get(5, TimeUnit.SECONDS)
            assertEquals(RemoteWeatherFrame.Rejected.NotRedacted, receiver.take())
            assertEquals(RemoteWeatherFrame.Rejected.Denied, receiver.take())
        }
    }

    private fun send(
        receiver: DeveloperWeatherReceiver,
        bytes: ByteArray,
    ) {
        Socket(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)), receiver.port).use { socket ->
            DataOutputStream(socket.getOutputStream()).use {
                it.write(receiver.copyProof())
                it.writeInt(bytes.size)
                it.write(bytes)
            }
        }
    }
}
