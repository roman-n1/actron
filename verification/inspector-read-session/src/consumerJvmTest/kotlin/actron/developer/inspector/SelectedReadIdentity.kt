package actron.developer.inspector

import java.io.File
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory

/** Disposable selected identity. Every connection gets fresh TLS session state. */
internal class SelectedReadIdentity(
    private val keys: KeyManagerFactory,
    private val trust: TrustManagerFactory,
) {
    fun freshContext(): SSLContext {
        val context: SSLContext = SSLContext.getInstance("TLS")
        context.init(keys.keyManagers, trust.trustManagers, SecureRandom())
        return context
    }
}

/** An exact peer leaf rather than the platform trust store; shared JVM/Android fixture loader. */
internal fun loadSelectedReadIdentity(
    own: File,
    passwordFile: File,
    peerCertificate: File,
): SelectedReadIdentity {
    val password = passwordFile.readText().trimEnd().toCharArray()
    try {
        val keyStore: KeyStore = KeyStore.getInstance("PKCS12")
        own.inputStream().use { keyStore.load(it, password) }
        check(keyStore.isKeyEntry("peer"))
        val managers: KeyManagerFactory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        managers.init(keyStore, password)
        val peer: Certificate =
            peerCertificate.inputStream().use { input ->
                requireNotNull(CertificateFactory.getInstance("X.509").generateCertificate(input))
            }
        val trust: KeyStore = KeyStore.getInstance("PKCS12")
        own.inputStream().use { trust.load(it, password) }
        trust.deleteEntry("peer")
        check(trust.size() == 0)
        trust.setCertificateEntry("selected-peer", peer)
        val trustManagers: TrustManagerFactory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        trustManagers.init(trust)
        return SelectedReadIdentity(managers, trustManagers)
    } finally {
        password.fill('\u0000')
    }
}
