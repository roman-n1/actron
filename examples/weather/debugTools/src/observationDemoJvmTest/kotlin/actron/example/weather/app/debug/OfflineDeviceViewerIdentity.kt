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
internal fun loadOfflineDeviceIdentity(folder: File): SSLContext {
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
    val tls: SSLContext = SSLContext.getInstance("TLS")
    tls.init(keys.keyManagers, trust.trustManagers, SecureRandom())
    // No key files are needed once the TLS context has the disposable identities.
    check(keyFile.delete())
    check(File(folder, "viewer.der").delete())
    check(File(folder, "password").delete())
    return tls
}
