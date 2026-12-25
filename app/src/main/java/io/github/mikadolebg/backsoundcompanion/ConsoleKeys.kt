package io.github.mikadolebg.backsoundcompanion

import android.annotation.SuppressLint
import android.content.Context
import android.net.http.SslCertificate
import android.os.Build
import android.util.Base64
import java.io.ByteArrayInputStream
import java.security.MessageDigest
import java.security.PublicKey
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.X509TrustManager

/**
 * The keys of the consoles' secure pages. A console signs its own certificate, which nothing
 * else vouches for: the app takes the first key a console shows, then holds it to that key,
 * where a browser would ask its user to accept a warning. The certificate itself changes with
 * the console's address, not the key.
 */
class ConsoleKeys(context: Context) {
    private val kept = context.getSharedPreferences("console_keys", Context.MODE_PRIVATE)

    /** Whether [console] showed [key] before; null when it never showed any. */
    fun isKnown(console: String, key: String): Boolean? = kept.getString(console, null)?.let { it == key }

    fun keep(console: String, key: String) = kept.edit().putString(console, key).apply()

    /** Secure sockets that open for the key [console] is known by, and for no other. */
    fun sockets(console: String): SSLSocketFactory {
        val context = SSLContext.getInstance("TLS")
        context.init(null, arrayOf(Known(console)), null)
        return context.socketFactory
    }

    @SuppressLint("CustomX509TrustManager") // no authority vouches for a console: its key does
    private inner class Known(private val console: String) : X509TrustManager {
        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
            if (isKnown(console, digest(chain[0].publicKey)) != true)
                throw CertificateException("not the key of this console")
        }

        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String): Unit =
            throw CertificateException("no client is expected")

        override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
    }

    companion object {
        /** The digest of [certificate]'s key; null when it cannot be read. */
        fun of(certificate: SslCertificate): String? = x509(certificate)?.let { digest(it.publicKey) }

        private fun digest(key: PublicKey): String =
            Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(key.encoded), Base64.NO_WRAP)

        private fun x509(certificate: SslCertificate): X509Certificate? {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) return certificate.x509Certificate
            val bytes = SslCertificate.saveState(certificate).getByteArray("x509-certificate") ?: return null
            return try {
                CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(bytes)) as X509Certificate
            } catch (_: CertificateException) {
                null
            }
        }
    }
}
