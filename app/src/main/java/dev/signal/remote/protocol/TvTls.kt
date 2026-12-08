package dev.signal.remote.protocol

import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.KeyManager
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

fun fingerprint(certificate: X509Certificate): String =
    MessageDigest.getInstance("SHA-256").digest(certificate.publicKey.encoded)
        .joinToString("") { "%02x".format(it.toInt() and 255) }

class TvTrust(private val pinnedKey: String) : X509TrustManager {
    @Volatile var peerKey = ""
        private set

    override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) {
        val key = fingerprint(chain.firstOrNull() ?: throw CertificateException("Missing TV certificate"))
        if (pinnedKey.isNotEmpty() && key != pinnedKey) {
            throw CertificateException("TV certificate changed", TrustChanged())
        }
        peerKey = key
    }

    override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) {
        throw CertificateException("Client authentication is unsupported")
    }

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()

    fun context(identity: KeyManager? = null): SSLContext = SSLContext.getInstance("TLS").apply {
        init(identity?.let { arrayOf(it) }, arrayOf(this@TvTrust), null)
    }
}

fun Throwable.causedByTrustChange(): Boolean = generateSequence(this) { it.cause }.any { it is TrustChanged }
