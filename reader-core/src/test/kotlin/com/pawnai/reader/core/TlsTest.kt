package com.pawnai.reader.core

import com.pawnai.assistant.sdk.HttpFailure
import com.pawnai.assistant.sdk.PawnHttp
import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsServer
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.security.KeyStore
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.After
import org.junit.Test

class TlsTest {
    private val dir: File = Files.createTempDirectory("tls").toFile()
    private val servers = mutableListOf<HttpsServer>()

    /** A server with a certificate of its own making, as `make ssl-cert` gives. */
    private fun server(name: String): Pair<String, String> {
        val store = File(dir, "$name.p12")
        val keytool = File(System.getProperty("java.home"), "bin/keytool").path
        val done = ProcessBuilder(keytool, "-genkeypair", "-alias", "a", "-keyalg", "EC", "-dname", "CN=$name", "-storetype", "PKCS12", "-keystore", store.path, "-storepass", "changeit")
            .redirectErrorStream(true).start()
        check(done.waitFor(20, TimeUnit.SECONDS) && done.exitValue() == 0) { done.inputStream.bufferedReader().readText() }
        val ks = KeyStore.getInstance("PKCS12").apply { store.inputStream().use { load(it, "changeit".toCharArray()) } }
        val km = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(ks, "changeit".toCharArray()) }
        val ctx = SSLContext.getInstance("TLS").apply { init(km.keyManagers, null, null) }
        val s = HttpsServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        s.httpsConfigurator = HttpsConfigurator(ctx)
        s.createContext("/") { x -> x.sendResponseHeaders(200, 2); x.responseBody.use { it.write("{}".toByteArray()) } }
        s.start(); servers += s
        return "https://127.0.0.1:${s.address.port}" to Tls.fingerprint(ks.getCertificate("a") as X509Certificate)
    }

    @After fun stop() { servers.forEach { it.stop(0) }; dir.deleteRecursively() }

    @Test fun `only the paired certificate is accepted`() {
        val (url, print) = server("pawn")
        val (other, _) = server("impostor")
        val seen = Tls.look(url)
        assertThat(seen).isEqualTo(Tls.Seen(print, trusted = false))
        PawnHttp(url).apply { prepare = Tls.pin(seen.fingerprint) }.json("GET", "/x")
        assertThatThrownBy { PawnHttp(other).apply { prepare = Tls.pin(seen.fingerprint) }.json("GET", "/x") }.isInstanceOf(HttpFailure::class.java)
        assertThatThrownBy { PawnHttp(url).json("GET", "/x") }.isInstanceOf(HttpFailure::class.java)
    }
}
