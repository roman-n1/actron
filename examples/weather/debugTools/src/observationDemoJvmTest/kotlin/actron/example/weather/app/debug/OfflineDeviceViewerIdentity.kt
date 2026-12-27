package actron.example.weather.app.debug

import java.io.File
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory

/** Own private key and explicitly selected viewer certificate, never the default trust store. */
internal fun loadOfflineDeviceIdentity(folder: File): SSLContext = loadOfflineDeviceViewerIdentity(folder).freshContext()

/** A connection gets its own TLS session cache but the same explicitly provisioned key and trust anchors. */
internal class OfflineDeviceViewerIdentity(
    private val keys: KeyManagerFactory,
    private val trust: TrustManagerFactory,
) {
    fun freshContext(): SSLContext {
        val tls: SSLContext = SSLContext.getInstance("TLS")
        tls.init(keys.keyManagers, trust.trustManagers, SecureRandom())
        return tls
    }
}

internal fun loadOfflineDeviceViewerIdentity(folder: File): OfflineDeviceViewerIdentity {
    val secret = File(folder, "password").readText().toCharArray()
    val keyFile = File(folder, "device.p12")
    val own: KeyStore = KeyStore.getInstance("PKCS12")
    keyFile.inputStream().use { own.load(it, secret) }
    val keys: KeyManagerFactory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
    keys.init(own, secret)
    val factory: CertificateFactory = CertificateFactory.getInstance("X.509")
    val trusted =
        File(folder, "viewer.der").inputStream().use {
            val certificate: Certificate = factory.generateCertificate(it)
            certificate
        }
    val anchors: KeyStore = KeyStore.getInstance("PKCS12")
    keyFile.inputStream().use { anchors.load(it, secret) }
    anchors.deleteEntry("peer")
    anchors.setCertificateEntry("viewer", trusted)
    val trust: TrustManagerFactory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
    trust.init(anchors)
    // No key files are needed after the isolated managers own the disposable identity.
    check(keyFile.delete())
    check(File(folder, "viewer.der").delete())
    check(File(folder, "password").delete())
    return OfflineDeviceViewerIdentity(keys, trust)
}
