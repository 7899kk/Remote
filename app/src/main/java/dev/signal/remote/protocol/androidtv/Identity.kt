package dev.signal.remote.protocol.androidtv

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import dev.signal.remote.protocol.PairingRejected
import dev.signal.remote.protocol.REMOTE_APP_NAME
import java.net.Socket
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.util.Calendar
import javax.net.ssl.X509ExtendedKeyManager
import javax.security.auth.x500.X500Principal

internal class Identity(val alias: String) : X509ExtendedKeyManager() {
    private val store = keyStore()
    private val entry = store.getEntry(alias, null) as? KeyStore.PrivateKeyEntry ?: throw PairingRejected()
    val certificate: X509Certificate = entry.certificate as X509Certificate

    override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?) =
        alias.takeIf { keyType?.any { it.startsWith("RSA") } == true }

    override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?) =
        if (keyType?.startsWith("RSA") == true) arrayOf(alias) else null

    override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: Socket?): String? = null
    override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = null
    override fun getCertificateChain(alias: String?): Array<X509Certificate>? =
        arrayOf(certificate).takeIf { alias == this.alias }
    override fun getPrivateKey(alias: String?): PrivateKey? = entry.privateKey.takeIf { alias == this.alias }

    companion object {
        private fun keyStore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

        fun create(alias: String): Identity {
            val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
                .setKeySize(2048)
                .setDigests(
                    KeyProperties.DIGEST_SHA1, KeyProperties.DIGEST_SHA256,
                    KeyProperties.DIGEST_SHA384, KeyProperties.DIGEST_SHA512
                )
                .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1, KeyProperties.SIGNATURE_PADDING_RSA_PSS)
                .setCertificateSubject(X500Principal("CN=$REMOTE_APP_NAME"))
                .setCertificateNotBefore(Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -1) }.time)
                .setCertificateNotAfter(Calendar.getInstance().apply { add(Calendar.YEAR, 15) }.time)
                .build()
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore").apply {
                initialize(spec)
                generateKeyPair()
            }
            return Identity(alias)
        }

        fun delete(alias: String) {
            if (alias.isNotEmpty()) keyStore().deleteEntry(alias)
        }
    }
}
