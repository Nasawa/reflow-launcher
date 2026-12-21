package dev.nasawa.configlauncher.fetch

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.UnknownHostException
import java.security.KeyStore
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.TrustManagerFactory

/** One request as the test server saw it: the raw bytes. Never printed with a secret in a failing message by the tests that use one. */
class SeenRequest(val raw: ByteArray) {
    val text: String get() = String(raw, Charsets.ISO_8859_1)
    val line: String get() = text.substringBefore("\r\n")
    val target: String get() = line.split(' ').getOrElse(1) { "" }
    fun header(name: String): String? = text.substringAfter("\r\n").substringBefore("\r\n\r\n").split("\r\n")
        .firstOrNull { it.substringBefore(':').equals(name, ignoreCase = true) }?.substringAfter(':')?.trim()
    fun headerNames(): List<String> = text.substringAfter("\r\n").substringBefore("\r\n\r\n").split("\r\n").filter { ':' in it }.map { it.substringBefore(':').lowercase() }
}

/** A tiny HTTP/1.1 server on loopback. [handler] returns the whole response; null means "never answer" (the connection stays open until [close]). */
class TestServer(tls: SSLContext? = null, private val handler: (SeenRequest) -> ByteArray?) : Closeable {
    private val server: ServerSocket = (tls?.serverSocketFactory?.createServerSocket(0, 50, InetAddress.getByName("127.0.0.1")) ?: ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")))
    val port: Int get() = server.localPort
    val requests = CopyOnWriteArrayList<SeenRequest>()
    private val stop = CountDownLatch(1)
    private val open = CopyOnWriteArrayList<Socket>()

    init {
        Thread {
            while (!server.isClosed) {
                val s = try { server.accept() } catch (_: Exception) { break }
                open += s
                Thread { serve(s) }.apply { isDaemon = true }.start()
            }
        }.apply { isDaemon = true }.start()
    }

    private fun serve(s: Socket) {
        try {
            val input = s.getInputStream(); val buf = ByteArrayOutputStream()
            while (!buf.toString(Charsets.ISO_8859_1).contains("\r\n\r\n")) { val c = input.read(); if (c < 0) return; buf.write(c) }
            val req = SeenRequest(buf.toByteArray()); requests += req
            val out = handler(req)
            if (out == null) { stop.await(); return }
            s.getOutputStream().apply { write(out); flush() }
        } catch (_: Exception) {
        } finally { runCatching { s.close() } }
    }

    override fun close() { stop.countDown(); runCatching { server.close() }; open.forEach { runCatching { it.close() } } }

    companion object {
        fun response(status: Int, body: String = "", headers: Map<String, String> = emptyMap(), reason: String = "OK"): ByteArray =
            response(status, body.toByteArray(Charsets.UTF_8), headers, reason)
        fun response(status: Int, body: ByteArray, headers: Map<String, String> = emptyMap(), reason: String = "OK"): ByteArray {
            val sb = StringBuilder("HTTP/1.1 $status $reason\r\n")
            for ((k, v) in headers) sb.append("$k: $v\r\n")
            if (headers.keys.none { it.equals("content-length", true) || it.equals("transfer-encoding", true) }) sb.append("Content-Length: ${body.size}\r\n")
            sb.append("Connection: close\r\n\r\n")
            return sb.toString().toByteArray(Charsets.ISO_8859_1) + body
        }
        fun json(body: String = """{"ok":true}""") = response(200, body, mapOf("Content-Type" to "application/json"))
        fun redirect(location: String, status: Int = 302) = response(status, "", mapOf("Location" to location), "Found")
    }
}

/** Names to addresses, with no real DNS. A literal address passes through; an unknown name is an [UnknownHostException]. [calls] counts the lookups per name. */
class FakeDns(private val table: MutableMap<String, List<InetAddress>> = mutableMapOf()) : Dns {
    val calls = CopyOnWriteArrayList<String>()
    /** A name's answers, one list per lookup in order (the last one repeats): for a name whose answer changes. */
    private val sequences = mutableMapOf<String, List<List<InetAddress>>>()
    fun set(name: String, vararg ips: String) { table[name] = ips.map(::addr) }
    fun sequence(name: String, vararg answers: List<String>) { sequences[name] = answers.map { l -> l.map(::addr) } }
    override fun resolve(host: String): List<InetAddress> {
        calls += host
        sequences[host]?.let { seq -> val n = calls.count { it == host } - 1; return seq[minOf(n, seq.size - 1)] }
        table[host]?.let { return it }
        if (host.any { it.isLetter() } && ':' !in host) throw UnknownHostException(host)
        return listOf(addr(host))
    }
    companion object {
        /** A literal parsed without DNS; a 16-byte form is kept as written (NAT64 stays IPv6). */
        fun addr(s: String): InetAddress = InetAddress.getByName(s)
    }
}

/** Connects every request to the test server on loopback, whatever address was asked for, and remembers what was asked. */
class RoutedConnector(private val route: (InetAddress, Int) -> Int = { _, p -> p }) : Connector {
    val asked = CopyOnWriteArrayList<InetAddress>()
    override fun connect(address: InetAddress, port: Int, timeoutMs: Int): Socket {
        asked += address
        val s = Socket(java.net.Proxy.NO_PROXY)
        s.connect(InetSocketAddress(InetAddress.getByName("127.0.0.1"), route(address, port)), timeoutMs)
        return s
    }
}

/** A throw-away self-signed certificate for `ha.example.com` (and 127.0.0.1) made with the JDK's keytool at test time: no key is committed. */
object TestTls {
    private val dir: File by lazy { java.nio.file.Files.createTempDirectory("reflow-tls").toFile().also { it.deleteOnExit() } }
    private fun make(name: String, cn: String, startDate: String? = null, validity: String = "2", san: Boolean = true): File {
        val ks = File(dir, "$name.p12")
        val keytool = File(System.getProperty("java.home"), "bin/keytool").path
        val args = mutableListOf(keytool, "-genkeypair", "-alias", "t", "-keyalg", "RSA", "-keysize", "2048", "-validity", validity, "-dname", "CN=$cn")
        if (san) args += listOf("-ext", "san=dns:$cn,ip:127.0.0.1")
        if (startDate != null) args += listOf("-startdate", startDate)
        args += listOf("-storetype", "PKCS12", "-keystore", ks.path, "-storepass", "changeit", "-keypass", "changeit")
        val p = ProcessBuilder(args)
            .redirectErrorStream(true).start()
        val out = p.inputStream.readBytes(); check(p.waitFor() == 0) { String(out) }
        ks.deleteOnExit()
        return ks
    }
    private fun load(f: File) = KeyStore.getInstance("PKCS12").apply { f.inputStream().use { load(it, "changeit".toCharArray()) } }
    val good: File by lazy { make("good", "ha.example.com") }
    val other: File by lazy { make("other", "ha.example.com") }
    /** #371 M2 (§9): an expired self-signed certificate for ha.example.com. */
    val expired: File by lazy { make("expired", "ha.example.com", startDate = "-10d", validity = "2") }
    /** A self-signed certificate for ha.example.com that is not valid yet. */
    val future: File by lazy { make("future", "ha.example.com", startDate = "+10d", validity = "2") }
    /** A self-signed certificate for other.example.com only (its CN/SAN don't match ha.example.com). */
    val wrongName: File by lazy { make("wrongname", "other.example.com") }

    /** The leaf certificate in [ks]. */
    fun leaf(ks: File = good): java.security.cert.X509Certificate = load(ks).getCertificate("t") as java.security.cert.X509Certificate

    /** A trust manager that trusts exactly [ks]'s certificate (standing for "a publicly trusted certificate"). */
    fun trustManager(ks: File = good): javax.net.ssl.X509TrustManager {
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(load(ks)) }
        return tmf.trustManagers.filterIsInstance<javax.net.ssl.X509TrustManager>().first()
    }

    fun server(ks: File = good): SSLContext = SSLContext.getInstance("TLS").apply {
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(load(ks), "changeit".toCharArray()) }
        init(kmf.keyManagers, null, null)
    }
    /** A client that trusts exactly [ks]'s certificate (standing for "a publicly trusted certificate"). */
    fun client(ks: File = good): SSLContext = SSLContext.getInstance("TLS").apply {
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(load(ks)) }
        init(null, tmf.trustManagers, null)
    }
}
