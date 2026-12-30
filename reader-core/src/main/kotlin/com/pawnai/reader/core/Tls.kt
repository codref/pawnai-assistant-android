package com.pawnai.reader.core

import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

/**
 * A home server usually has a certificate of its own making. The reader shows its fingerprint at pairing, the
 * portal shows the same one, and from then on only that certificate is accepted. A certificate the system
 * trusts already is left to the system, so its renewals do not lock the reader out.
 */
object Tls {
    data class Seen(val fingerprint: String, val trusted: Boolean)

    /** SHA-256 of the certificate at [url], and whether the system trusts it for that name. Sends no data. */
    fun look(url: String, timeoutMs: Int = 6_000): Seen {
        val u = URL(url)
        val port = if (u.port > 0) u.port else 443
        var leaf: X509Certificate? = null
        val curious = trust { leaf = it }
        socket(curious, u.host, port, timeoutMs).use { it.startHandshake() }
        val trusted = runCatching {
            val plain = SSLContext.getInstance("TLS").apply { init(null, null, null) }
            open(plain, u.host, port, timeoutMs).use { s ->
                s.sslParameters = s.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
                s.startHandshake()
            }
        }.isSuccess
        return Seen(fingerprint(leaf ?: throw CertificateException("no certificate")), trusted)
    }

    /** For PawnHttp.prepare: accept the pinned certificate and no other. "" pins nothing. */
    fun pin(fingerprint: String): (HttpURLConnection) -> Unit {
        if (fingerprint.isEmpty()) return {}
        val factory = context(trust { if (fingerprint(it) != fingerprint) throw CertificateException("another certificate than the one paired with") }).socketFactory
        // The certificate itself was compared: which name it carries does not matter.
        val names = HostnameVerifier { _, _ -> true }
        return { c -> if (c is HttpsURLConnection) { c.sslSocketFactory = factory; c.hostnameVerifier = names } }
    }

    fun fingerprint(c: X509Certificate): String = MessageDigest.getInstance("SHA-256").digest(c.encoded).joinToString("") { "%02X".format(it) }

    private fun socket(tm: X509TrustManager, host: String, port: Int, timeoutMs: Int) = open(context(tm), host, port, timeoutMs)
    private fun open(ctx: SSLContext, host: String, port: Int, timeoutMs: Int): SSLSocket {
        val raw = Socket().apply { connect(InetSocketAddress(host, port), timeoutMs); soTimeout = timeoutMs }
        return ctx.socketFactory.createSocket(raw, host, port, true) as SSLSocket
    }
    private fun context(tm: X509TrustManager) = SSLContext.getInstance("TLS").apply { init(null, arrayOf(tm), null) }

    private fun trust(check: (X509Certificate) -> Unit) = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = throw CertificateException("not a server")
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = check(chain?.firstOrNull() ?: throw CertificateException("no certificate"))
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }
}
