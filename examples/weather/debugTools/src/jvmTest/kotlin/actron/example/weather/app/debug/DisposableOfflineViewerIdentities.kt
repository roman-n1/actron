package actron.example.weather.app.debug

import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.Certificate
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory

/** Disposable keys for synthetic loopback demonstrations only. Never uses the system trust store. */
internal object DisposableOfflineViewerIdentities {
    fun localPair(): Pair<SSLContext, SSLContext> =
        withTemporaryFolder { folder, password ->
            val server = identity(folder, "server", password)
            val client = identity(folder, "client", password)
            context(server, client, password) to context(client, server, password)
        }

    /** Provision only the disposable emulator's own key and the viewer's public certificate. */
    fun viewerForDevice(provision: (Path, Path, Path) -> Unit): SSLContext =
        withTemporaryFolder { folder, password ->
            val viewer = identity(folder, "viewer", password)
            val device = identity(folder, "device", password)
            val certificate: Certificate = KeyStore.getInstance(viewer.toFile(), password.toCharArray()).getCertificate("peer")
            val certificateFile: Path = folder.resolve("viewer.der")
            val passwordFile: Path = folder.resolve("password")
            Files.write(certificateFile, certificate.encoded)
            Files.writeString(passwordFile, password)
            provision(device, certificateFile, passwordFile)
            context(viewer, device, password)
        }

    fun withTemporaryIdentities(block: (SSLContext, SSLContext, SSLContext, SSLContext) -> Unit) {
        val identities =
            withTemporaryFolder { folder, password ->
                val server = identity(folder, "server", password)
                val client = identity(folder, "client", password)
                val other = identity(folder, "untrusted", password)
                listOf(
                    context(server, client, password),
                    context(client, server, password),
                    context(other, server, password),
                    context(other, client, password),
                )
            }
        block(identities[0], identities[1], identities[2], identities[3])
    }

    private fun <T : Any> withTemporaryFolder(block: (Path, String) -> T): T {
        val folder: Path = Files.createTempDirectory("actron-offline-tls-")
        val password = UUID.randomUUID().toString()
        try {
            return block(folder, password)
        } finally {
            check(folder.toFile().deleteRecursively()) { "Could not remove disposable local identities" }
        }
    }

    private fun identity(
        folder: Path,
        name: String,
        password: String,
    ): Path {
        val path: Path = folder.resolve("$name.p12")
        val executable = if (System.getProperty("os.name").startsWith("Windows")) "keytool.exe" else "keytool"
        val keytool: Path = Path.of(System.getProperty("java.home"), "bin", executable)
        val process: Process =
            ProcessBuilder(
                keytool.toString(),
                "-genkeypair",
                "-alias",
                "peer",
                "-keyalg",
                "EC",
                "-groupname",
                "secp256r1",
                "-dname",
                "CN=$name",
                "-validity",
                "2",
                "-storetype",
                "PKCS12",
                "-keystore",
                path.toString(),
                "-storepass",
                password,
                "-keypass",
                password,
                "-noprompt",
            ).redirectErrorStream(true).redirectOutput(folder.resolve("$name.log").toFile()).start()
        try {
            check(process.waitFor(15, TimeUnit.SECONDS)) { "Test keytool timed out" }
            check(process.exitValue() == 0) { Files.readString(folder.resolve("$name.log")) }
        } finally {
            process.destroyForcibly()
        }
        return path
    }

    private fun context(
        own: Path,
        trusted: Path,
        secret: String,
    ): SSLContext {
        val password = secret.toCharArray()
        val keyManagers: KeyManagerFactory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        keyManagers.init(KeyStore.getInstance(own.toFile(), password), password)
        val certificate: Certificate = KeyStore.getInstance(trusted.toFile(), password).getCertificate("peer")
        val trust: KeyStore = KeyStore.getInstance(own.toFile(), password)
        trust.deleteEntry("peer")
        trust.setCertificateEntry("peer", certificate)
        val trustManagers: TrustManagerFactory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        trustManagers.init(trust)
        val tls: SSLContext = SSLContext.getInstance("TLS")
        tls.init(keyManagers.keyManagers, trustManagers.trustManagers, SecureRandom())
        return tls
    }
}
