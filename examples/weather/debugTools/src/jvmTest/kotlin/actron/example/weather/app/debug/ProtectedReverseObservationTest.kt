package actron.example.weather.app.debug

import actron.developer.session.DisposableReadSessionIdentities
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetAddress
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotSame

class ProtectedReverseObservationTest {
    @Test
    fun providerCanBeTlsClientWithoutBecomingTheViewerOrDisclosingBeforeConsent() {
        val folder: Path = Files.createTempDirectory("actron-reverse-device")
        try {
            val viewer =
                DisposableReadSessionIdentities.viewerForDevice { key, certificate, password ->
                    Files.copy(key, folder.resolve("device.p12"))
                    Files.copy(certificate, folder.resolve("viewer.der"))
                    Files.copy(password, folder.resolve("password"))
                }
            val device = loadOfflineDeviceViewerIdentity(folder.toFile())
            val first = device.freshContext()
            val second = device.freshContext()
            assertNotSame(first, second, "Each connection authenticates without the previous TLS session cache")
            assertNotSame(first.clientSessionContext, second.clientSessionContext)
            val remaining: java.util.stream.Stream<Path> = Files.list(folder)
            remaining.use { assertEquals(0L, it.count(), "Identity files removed before TLS use") }
            val router = OfflineWeatherViewerRouter()
            router.observe(OfflineSearchPhase.Loading)
            val loopback: InetAddress = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
            (viewer.serverSocketFactory.createServerSocket(0, 1, loopback) as SSLServerSocket).use { listener ->
                listener.needClientAuth = true
                listener.enabledProtocols = arrayOf("TLSv1.3")
                listener.soTimeout = 5_000
                val provider =
                    FutureTask<Unit> {
                        listOf(first, second).forEachIndexed { attempt, context ->
                            val socket = context.socketFactory.createSocket(loopback, listener.localPort) as SSLSocket
                            socket.enabledProtocols = arrayOf("TLSv1.3")
                            ProtectedOfflineWeatherViewer.provideOverReverseTunnel(socket, router) { attempt == 1 }
                        }
                    }
                Thread(provider).start()
                try {
                    view(listener) { input, output ->
                        output.writeInt(1)
                        assertEquals(1, input.readUnsignedByte())
                        assertEquals(0, input.readUnsignedByte())
                        assertEquals(-1, input.read())
                    }
                    view(listener) { input, output ->
                        output.writeInt(1)
                        assertEquals(1, input.readUnsignedByte())
                        assertEquals(2, input.readUnsignedByte())
                        output.writeByte(1)
                        assertEquals(
                            OfflineSearchObservation(1, OfflineSearchPhase.Loading),
                            assertIs<OfflineObservationPoll.Ready>(ProtectedOfflineWeatherViewer.readObservation(input)).observation,
                        )
                    }
                } finally {
                    listener.close()
                    router.close()
                    provider.get(10, TimeUnit.SECONDS)
                }
            }
        } finally {
            check(folder.toFile().deleteRecursively())
        }
    }

    private fun view(
        listener: SSLServerSocket,
        exercise: (DataInputStream, DataOutputStream) -> Unit,
    ) {
        (listener.accept() as SSLSocket).use { socket ->
            socket.soTimeout = 5_000
            socket.startHandshake()
            exercise(DataInputStream(socket.inputStream), DataOutputStream(socket.outputStream))
        }
    }
}
