package actron.example.weather.android

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.DataInputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.io.encoding.Base64

class UsbWeatherSenderTest {
    private val proof = ByteArray(32) { it.toByte() }
    private val encoded = Base64.UrlSafe.encode(proof).trimEnd('=')

    @Test
    fun sendsTheExactBoundedFrameToIpv4Loopback() {
        val frozen = """{"synthetic":"redacted fixture"}""".encodeToByteArray()
        val outcome =
            sendToLoopback(frozen) { socket ->
                val input = DataInputStream(socket.getInputStream())
                assertArrayEquals(proof, ByteArray(32).also(input::readFully))
                assertEquals(frozen.size, input.readInt())
                assertArrayEquals(frozen, ByteArray(frozen.size).also(input::readFully))
            }
        assertEquals(UsbWeatherWrite.Written, outcome)
    }

    @Test
    fun unexpectedPeerDataNeverReportsWritten() {
        val frozen = byteArrayOf(1, 2, 3)
        val outcome =
            sendToLoopback(frozen) { socket ->
                val input = DataInputStream(socket.getInputStream())
                input.readFully(ByteArray(proof.size))
                assertEquals(frozen.size, input.readInt())
                input.readFully(ByteArray(frozen.size))
                socket.getOutputStream().write(1)
            }
        assertEquals(UsbWeatherWrite.Unavailable, outcome)
    }

    private fun sendToLoopback(
        frozen: ByteArray,
        readPeer: (Socket) -> Unit,
    ): UsbWeatherWrite =
        runBlocking {
            ServerSocket().use { listener ->
                listener.bind(InetSocketAddress(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)), 0))
                listener.soTimeout = 2_000
                val sender = async { writeUsbWeather("aw1:${listener.localPort}:$encoded", frozen) }
                withContext(Dispatchers.IO) {
                    val socket: Socket = listener.accept()
                    socket.use {
                        socket.soTimeout = 2_000
                        readPeer(socket)
                    }
                }
                sender.await()
            }
        }

    @Test
    fun rejectsNonCanonicalOrOutOfRangePairingAndUnboundedPayloads() =
        runBlocking {
            for (code in listOf("aw1:0:$encoded", "aw1:65536:$encoded", "aw1:0123:$encoded", "aw1:localhost:12:$encoded", "aw1:123:$encoded=", "AW1:123:$encoded")) {
                assertEquals(UsbWeatherWrite.InvalidCode, writeUsbWeather(code, byteArrayOf(1)))
            }
            assertEquals(UsbWeatherWrite.InvalidSize, writeUsbWeather("aw1:123:$encoded", ByteArray(0)))
            assertEquals(UsbWeatherWrite.InvalidSize, writeUsbWeather("aw1:123:$encoded", ByteArray(512 * 1024 + 1)))
        }
}
