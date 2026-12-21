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

    /**
     * #371 M3: PKCS#12 files (password changeit, alias t) made with python-cryptography, for cases keytool can't make.
     * [embedded] names: forged-self (issuer == subject, signed by another key), ca-chain (leaf ha.example.com signed by
     * "Test CA example", with the CA), forged-ca (same, leaf signature by another key), forged-ca-alone (that leaf without the CA),
     * nosan (self-signed, CN ha.example.com, no SAN), wild (SAN *.example.com), v6 (SAN IP 2001:db8::10),
     * trailing (SAN dns ha.example.com. and IP 2001:db8::10).
     */
    fun embedded(name: String): File {
        val f = File(dir, "emb-$name.p12")
        if (!f.exists()) { f.writeBytes(java.util.Base64.getDecoder().decode(EMBEDDED.getValue(name))); f.deleteOnExit() }
        return f
    }

    /** Every certificate in [ks], leaf first. */
    fun chain(ks: File): List<java.security.cert.X509Certificate> = load(ks).getCertificateChain("t").map { it as java.security.cert.X509Certificate }

    private val EMBEDDED = mapOf(
        "forged-self" to "MIIDygIBAzCCA4AGCSqGSIb3DQEHAaCCA3EEggNtMIIDaTCCAioGCSqGSIb3DQEHBqCCAhswggIXAgEAMIICEAYJKoZIhvcNAQcBMF8GCSqGSIb3DQEFDTBSMDEGCSqGSIb3DQEFDDAkBBDm2O4bCtjzs83CbDQnHDPIAgJOIDAMBggqhkiG9w0CCQUAMB0GCWCGSAFlAwQBKgQQjXBY+opylhQmcNvwLNYLEoCCAaDVpoj00htYb5i6Wpm8rVsJHMmGDRbkJv9NESwfXSd3qXCS522vjBmoWEXkP5E4BWO+31JExMgghb302DMlSknrZe3F0Q1tPvRg7opIH4OHTJy6/YeTgZb+FgftlkEIf+CxjmOM7Gi+UrPLB9iTTVt7he3Tr9DQ9QDSx8o1/qIp4BWof7Q4pfsckIdd8LWFnlMynysWZ1LKOeO7GW9/E6qqdj3SW9BLRyS0HWf9T3N/d/Y3z9tngUwuSETiU68Xie7cqJ4Psx3CP2lW3q2T142Hfy4ANEJBkqMWa4U11H8znGkaTR9Ofh8eOgtwBKs+HGFrDdintNer+K6NBv6aFy0WRNtNXQqvRw8KQorqgjcOKY7izWHQllT7UfZVHoxbhO6Zc2BV8M1N3eVFRuaK+bNtslUxJVkiqAdgq1jRYirzaekHrs/VBk5XW77ORNiPtiE4v6fGvux0bNjzCj0RNCQXL2htKmo7Ybxla1GEO2himooJy1ZgFR/uf38c4ccO4iDMfqZmpqpi4mFJ/swBd+9Rpd3hBTwONNahC0zw7bKmzzCCATcGCSqGSIb3DQEHAaCCASgEggEkMIIBIDCCARwGCyqGSIb3DQEMCgECoIH3MIH0MF8GCSqGSIb3DQEFDTBSMDEGCSqGSIb3DQEFDDAkBBB/NrfanJ5BHLXdG8quTi+3AgJOIDAMBggqhkiG9w0CCQUAMB0GCWCGSAFlAwQBKgQQQ683gmLgbSShhSi/IxCiKQSBkL+Ag7wkrMElowKtIQpDdvwONMJZgIZSWzlHS+hUlST0tiBXQTm4/c1zYZ5OHUnlEI7WfupNY6wzWzLVl5qDkASxurbF8nUSzqSlIzmTwQfcmSpBZqF068c/a3L8WgMv+yfxPtbAG9TcN/fI9dTh+ldwGvh61Pd0n9MwEt0jsrlVCJ8PHXYqjNiqE5RL+gyKaTETMBEGCSqGSIb3DQEJFDEEHgIAdDBBMDEwDQYJYIZIAWUDBAIBBQAEIBJvfpds/i4ZmHtdEqcPC4PEsO5x9QJYjzjNhIhDx2uhBAja3QZ3aOm1DQICCAA=",
        "forged-ca" to "MIIFSgIBAzCCBQAGCSqGSIb3DQEHAaCCBPEEggTtMIIE6TCCA6oGCSqGSIb3DQEHBqCCA5swggOXAgEAMIIDkAYJKoZIhvcNAQcBMF8GCSqGSIb3DQEFDTBSMDEGCSqGSIb3DQEFDDAkBBAdD+fapR//kWuC2e6Jzj9bAgJOIDAMBggqhkiG9w0CCQUAMB0GCWCGSAFlAwQBKgQQA9ZfASa44jIkAWeoTDu+SoCCAyCuBvKPSJ1bQ7Zg1Mc7399hsjta6pYfTmFHdG2IfVGkEQbEm7qnKK/oT3O+iH7bJQoY18VVywncydGlN7Qdw/cZ1YiFfCu7+dHfWy75+HRFKwe35kdqEFf2FlUK3miZZ8IMT0PAyD2avQiJHhq5L9HDo210At2ASdDlRXhjNuAAprMZ0CT6qScqNHk99GFeN7+nvuZjUnphGyZmiseTm2RRWzs6xXk4Yc0Wa3+Vqxx+Fjvr328KBqyvi2Wb2UdpB0YXGsYJDZVp9FtVk1huhCVwI+1vlYcTRRVbs09KxjuSSAVvT6KzOCEWyrI3ODQbU6fVXzoAipDhwG5dvlw78Rg5OpA+sPizI8xF68mJc+Z9JlZirv2Jt2uahid98Qyv3QW2QaQpXFoCvt1AixZTIO5YjALvnsuPjkCBqeew/MX41Ril06lvyLg5bu4avNKUxCwRIKQ0sObi3dxQKihr82i086MBWybsHvv0YhtPJED65QhyqsKmQVueVYs5avIEoNRCzFlBTKzWlhZsRleNwBCUaLhfmM4hYcnnS0e+gJByYtnCdPnzV6jifK+EYWjW9iouRMSGakhel0GILNzlxR29qt+M/t5Chb64TuG0DdIRhvuV35l7+Q0AhpXTAQoPZsKkHvCUx+VXt8PwahbqojbfiVuVJUMq/pYg4bXkz9Yk8dOhFSLDS8vRgSHk9+ty/Q84PUL9jXRqXi00w2Nsl429WgtwnIRb0Gj5UOfLMqJw0RhUHf4rEQIx+eqE7E1l7sAAp1gA6h75SibxkfwpOPup8ofvb5+9OOvTBg8PqbO9cqLWXXJkY/3aESWlKLbeC3jXSmxhG7JkTukPzL3mXzJN7zLdqhTDxB6MssQ3PonDNY7Ylgt2NSVf3msuv7/8EIYwKhKhlWVsORi9EslZ7Zt1HDdDGxYoULgYkTbJ7V/7eChifN+fG/qjNZtY/tYjfugFQZkWXMbirHTYvkM2P+JRCyijNd0Viw+1aj3KjtbGEggf7xU56hz2OBmRfjO4Z1RtM3i7LjAx67oT3ybKlHW5CmTmIM96eHPQIGtTe9yp8jCCATcGCSqGSIb3DQEHAaCCASgEggEkMIIBIDCCARwGCyqGSIb3DQEMCgECoIH3MIH0MF8GCSqGSIb3DQEFDTBSMDEGCSqGSIb3DQEFDDAkBBAap/sQ2k+6urxIKGRZ+e6zAgJOIDAMBggqhkiG9w0CCQUAMB0GCWCGSAFlAwQBKgQQ6mwaeae4SXUCYiUI3EVXQASBkBMwQp5cKhL5Wkt7kkPhqMmo8dLNkGcTcWncFfSlr/3GuaUmI92BhDkuik7mZiO041+nUCMOKGReeCVzC30wgUbkNqtqB9CZEHGVla6GT3EqvllUvDTXpkIZ4wxA3g5Br/xn6NSz9imcQgOHmloAo9Z0fBG3wSYtWCoctp18r0coun4hSmFRiE58GqUUWvkbxTETMBEGCSqGSIb3DQEJFDEEHgIAdDBBMDEwDQYJYIZIAWUDBAIBBQAEID+vNURj8EbOmBPuuYdxkzS61BppPJikTYmYhEBLKlo2BAgFtZQsw3th3wICCAA=",
        "forged-ca-alone" to "MIIDygIBAzCCA4AGCSqGSIb3DQEHAaCCA3EEggNtMIIDaTCCAioGCSqGSIb3DQEHBqCCAhswggIXAgEAMIICEAYJKoZIhvcNAQcBMF8GCSqGSIb3DQEFDTBSMDEGCSqGSIb3DQEFDDAkBBBtjAT1v38eOAzFvJW7ROZxAgJOIDAMBggqhkiG9w0CCQUAMB0GCWCGSAFlAwQBKgQQBELKQz8z+VrAzdzKff8vgYCCAaCcLOzvQcxh2dvc4qecGdCaf8PkfCaCFO0zlK0B7ATNwF7rwZsQPEsPAOTX4Zhwhu9LMvtqgHJ7cApQLAfSFl+Z6I927THuuBDsZqB8gE0sp9tn/PDnw45MS7OKMSgtktSbxKmjdSWYA52n1Y3yxxlNeQdpQSSRuVxDDwqHPzq2Ej99GDyRwgqMp+yeMTNNW4VhXk2sweAGY8/Hsee2UHs5a+ZKMsFDkKn8nBTancYxoEp7PPpFN0yulJz3rrDwuUD+rh1hkHCIkdkbJ3ore3rlpnR/IcxjTMyxWfAxIQlUUjUMBfB5motAJ9vkaSSHvr4p7+29PctoA21MjCmU9u8vRGYgqQnvK4FHaLjE/4FDDjMZ6NiWuaOTXkLOVoOvVvjtqZjYFBdfqlh0tqyJB+CRT65tzWFPFXFY1I388KBoqmiWo6LhAkJBrPuW835ODrhxSVcTqEvBVbEheRog9To3ZE5DHyAmeoyYItvafVXtkdILGzg+hkr8bjTm5ewoLkjtTh1Y9Ru+n8KKxQWkcv9QZRlbWzHnyeQQsYBxd4t6fTCCATcGCSqGSIb3DQEHAaCCASgEggEkMIIBIDCCARwGCyqGSIb3DQEMCgECoIH3MIH0MF8GCSqGSIb3DQEFDTBSMDEGCSqGSIb3DQEFDDAkBBBS7UGWBv5hl5KSLpPPeKwRAgJOIDAMBggqhkiG9w0CCQUAMB0GCWCGSAFlAwQBKgQQKqq+kFdc2U4AjWLKFJBNHgSBkMxE93Bwdr8SNWDTulE7oLlsfljKrg8XykbKwB0Xg4nPxXThbEG3MhPIM1A0mboQdYbHvtTf0pP5AEUnVqPkWHGFJ0mury9WJsWYRFqKTRbCVvru1Ga1L14QbL5YtJ2W7XRJOOlwjQ7SACbOMJu0gUY9sZE0D3HGZdGO8OvRjR032zw0F3TtSRmzmPiU099tizETMBEGCSqGSIb3DQEJFDEEHgIAdDBBMDEwDQYJYIZIAWUDBAIBBQAEIK9aWFEisTSUnqPhtWnKzAax1Soqyw9ih2615BQKI4npBAhfEaGdgJ88nAICCAA=",
        "ca-chain" to "MIIFSgIBAzCCBQAGCSqGSIb3DQEHAaCCBPEEggTtMIIE6TCCA6oGCSqGSIb3DQEHBqCCA5swggOXAgEAMIIDkAYJKoZIhvcNAQcBMF8GCSqGSIb3DQEFDTBSMDEGCSqGSIb3DQEFDDAkBBA8Mf+jEqHsaM5GIpE6IiS5AgJOIDAMBggqhkiG9w0CCQUAMB0GCWCGSAFlAwQBKgQQwKV1p17fs7Ek5X4XckWhLYCCAyA7MfhnRzcBaYwlUkgODuMnXGxS3yqVaHZPWI5B4RTNAfTboZZfCddbIUdQnxdnM0W8tFao5iZyjwSdDA+71PjkkDZ2+mA0clmC3WFcM/8gkDpEW1/3wWaIdkKXMZL6qUFbYw/mNgKYKGR/c/rEnrEh9hSI1vv9GlotF/xdx6lOKTQ/1TW2SKXytFdg1QPD+peLQ+h8q3RIgZ/oAuFpmiImQE8o5wes2N43snjebdV1pNHvsImg5XA8hzyhw5GXoubtUsQQFmXnj/d/1E5GMROMKyMvYpuq4D7hVKD2vGjTsp/DJB6nyYqFSd6DUSHdxVY++RuDZxKU1+16vSRsr8a2qRX2bgnSSP5hqaAJxsUK7hyBKujrHgpnpEuAjUse69AgNvVcSEsLyQaSuB8dyPeEYJAXPxk3wivl9VdaLjFGltccfVcKBMQCmLto6Fc/uT30SJx71s1PUaJB1JZhGYSFACs1FOXQze+jtFq3Nth68qbiNvlwVDKmVj2/hgLCUDSsTGkqvFaTNBXHMkEUTdHsnxDVT7bBLNatS2goF/qFIqAmmLZ6LXjmNHCJhWekGIb/h6rOOKyC2Qhg/RF8K7sUzNLRbiMXWmMdS521H03MFDes3J6eJWEonLD4kctDtV2PwFoUFQqYyPf8TNva7M4Ks5e9J6Ee/EPSOltQhLJKGZGevvtOlrktnr27rOb9F6nXDPIjNJj9lBVPc+Ueg3rXHcsiQo8Pd0mGz05udOhpJPRoG8bS3SaxxXq0WiASgL3fWjDanADPyEFXkBNq+uKkNEJAMWRvVZO46NujhA5Hf3+0ZIH8kXdWsHg4DS8phsHepLMoo8uzLtBpF/emwelc1l6qwikuTlJq4qenjSjUQC13/Dt+NpKSR/TBA1cIle+amOAzg7apkGX4R+YjNIFWDqTQ7Qtd3aM9fhF0DBSiBXmPu1r7ToPt4PcMXchmVrTeAxX2Uu9vSVGAATIpBTJjSqtyXff0PqNBHwdkDfO3/EGjnSmQ2J3C+vTo3O9lO4c5NyQQBAXjG6WxXn+6f2/oV1MbxEtzoGu6CNMYvjITRTCCATcGCSqGSIb3DQEHAaCCASgEggEkMIIBIDCCARwGCyqGSIb3DQEMCgECoIH3MIH0MF8GCSqGSIb3DQEFDTBSMDEGCSqGSIb3DQEFDDAkBBBom2WlWIkGfu+Z4ivjUFkbAgJOIDAMBggqhkiG9w0CCQUAMB0GCWCGSAFlAwQBKgQQZNa/p6lsg3ealgB6uA4H8QSBkB5wqdsDUAFR4nRDU9CSCq66ISnE4ILu23zIvmwFJaNcnWM3k3Fi/fkhnlaCRWesmN41mPn5xmC2TNqkosNS8+4ACN0o+nRFjYIM1pUv2QnQ9GtKCygozJLU2BGiX+qqqCWXXxtSyB1GyJ7Us1q0KCNCmQJ47+HTNw8erGyWt+dPB+IEtM/xol1dIxmLF3yMDzETMBEGCSqGSIb3DQEJFDEEHgIAdDBBMDEwDQYJYIZIAWUDBAIBBQAEINGBASJtFYZoB196SHKCS8YqbKhyQOTitXohAr/+blb1BAjMHA6jZ0iiSAICCAA=",
        "nosan" to "MIIDqgIBAzCCA2AGCSqGSIb3DQEHAaCCA1EEggNNMIIDSTCCAgoGCSqGSIb3DQEHBqCCAfswggH3AgEAMIIB8AYJKoZIhvcNAQcBMF8GCSqGSIb3DQEFDTBSMDEGCSqGSIb3DQEFDDAkBBA6p1ypvyYrsLTFlNh5MWq+AgJOIDAMBggqhkiG9w0CCQUAMB0GCWCGSAFlAwQBKgQQK3NSLSZ+LQeOIn7qx96bDoCCAYBjjGewa1U6J0e7rBJ2xmxfExnkBOchF8BNxPuVTMV9EsAwqpW7ZVOr0lZuyVe3kru4+Dnkvl35oOp8CbRr8/3g7j9pA3SeOgUbstS9RLEdzHW2StU1CsntetMgkl9ZPjb0p6OMVUbwaf5v7R0fKZ4/IagZf7riTu1jDwpxwDTy4gonfJRCJv82WjII75ZjrMjnRFwrGL9mVRF/hWgfbF6jAIyGSEIcsxtkCHBt62kOve1JUaLxmjgRSAP8bFrF6YYZI4MXjf7ShrObIr8Fg+WQ4LeNhfVHUBsKWu6T3itybYT9MXme+rchPEfJCj18IhbJmoCitbls/YcYjqNO9eCI1L6VZOtLhLr415l8J6cWeNcIUuXZpRRUoIg3t+j8SvyybuXIw9PKxk1rjLswhLNcZ03KFCv+MhmD1RuAJI7ZbZMTdDMbzOB8t/hQhYLM/g7u2e/i+Hr0FtWn/Y0krPrT/wFxNaAAw1yCYAMPOh3r45WIg5pJkEt6aIbz3U9ck5kwggE3BgkqhkiG9w0BBwGgggEoBIIBJDCCASAwggEcBgsqhkiG9w0BDAoBAqCB9zCB9DBfBgkqhkiG9w0BBQ0wUjAxBgkqhkiG9w0BBQwwJAQQnRB4L/tYxb0PG12WPSfk+QICTiAwDAYIKoZIhvcNAgkFADAdBglghkgBZQMEASoEEFEtC0j051V1tJuCiZB3JukEgZAuHLE+TBLCP5jfFxH+Aj0/mNWvH3Ab8ZzLU/aCkfx8WFxBMAQzCf4dXBWglYmg5W4AMhy3DsfEazfABW02ju1BsIGPPgb8vlwBopu8C4NOAVa491ujEU/YTt/DiUdZvXh0n0REvpBpLVAi6nJy+tZfSKktWrLbBGtQ0bp2vHifqoyEzpNL0vLlsKS1vaIfvQQxEzARBgkqhkiG9w0BCRQxBB4CAHQwQTAxMA0GCWCGSAFlAwQCAQUABCBDm+P3j9t8VLSQ95lblP5q87z1d4xUJAOTUmc8aOkPmQQISURzCHs52gECAggA",
        "wild" to "MIIDugIBAzCCA3AGCSqGSIb3DQEHAaCCA2EEggNdMIIDWTCCAhoGCSqGSIb3DQEHBqCCAgswggIHAgEAMIICAAYJKoZIhvcNAQcBMF8GCSqGSIb3DQEFDTBSMDEGCSqGSIb3DQEFDDAkBBBZS0y/OugzlQxWzxmtEszwAgJOIDAMBggqhkiG9w0CCQUAMB0GCWCGSAFlAwQBKgQQb/EQ+Hnu+YJEl7Se86AdOoCCAZAYWx1fV1zg96RyWbDFAuhwIB7EnRqTOCNM8+VocmqEjsPrmaMio8jgdHj0kg4ZLp/j7T5FtkvTgqghIna/fqRtABnYfB4ItP+ljzpuLK8h7D4E3omHMw+i1R8R+hvTX4y82lUnCwPS7Kp0Fr8rSSL5++ASQ18qvMaMoqyzKB1G12aXhuIJtFtpwd77et+4stVkEi09iB0JHBryrVQ5UuMS+5XCekoQ7zFO7XkW1jv/RTVZWe/cxrV0iV3DR2Pj56y4dtVwJ7b8ooZLlIaYhi55SlHytdK4xrXc7v7D+cUas78tv/umyxYnzOQ69HocwJbIIfwgUW18+L/mYBf1VLfKYZ+u4hGL7zIvuLRbbLh0P4K+zHuYW6eFNVB24hQm6M1p64J7+MLEsCrB4ovYaD5eYmoqOXqg4paDEHBKzuGI3s32hnvFbpt9pnyaspzLyDdXBIbppBkWYk3DqK3gf4AQIcoQwX4dUgkawp7ncD9s1GcCNgGkUR8nuf4qJjcd3+ievrr/FKIW+SITZR2urmudMIIBNwYJKoZIhvcNAQcBoIIBKASCASQwggEgMIIBHAYLKoZIhvcNAQwKAQKggfcwgfQwXwYJKoZIhvcNAQUNMFIwMQYJKoZIhvcNAQUMMCQEEC/0kmDLDQbODlU6wBcSt0UCAk4gMAwGCCqGSIb3DQIJBQAwHQYJYIZIAWUDBAEqBBAWx/5uxETdAJKAa5+yZA5dBIGQWCU/nM99jKHYXYYYP+TuPr+VcaK/MudsjaKM2BM+1Yh3r/GHzHPz3NerTHoBXPEwC0wp9HI5bilrfFZgQO3XXzYMEGFnv/Hzygm1QoQVUwash1A0ThtmG5TgFhOCmNaxntZqxlnCtlzBn1cYgw0tPELyjUVezq5JdfEjrsiEgGs7XdJ51AGqTOZz1gjDKC0oMRMwEQYJKoZIhvcNAQkUMQQeAgB0MEEwMTANBglghkgBZQMEAgEFAAQgFTGazstweAy75cRG7pMfXwRY269aiTYVMxIax2avd7MECHp3+tygA5YxAgIIAA==",
        "trailing" to "MIID2gIBAzCCA5AGCSqGSIb3DQEHAaCCA4EEggN9MIIDeTCCAjoGCSqGSIb3DQEHBqCCAiswggInAgEAMIICIAYJKoZIhvcNAQcBMF8GCSqGSIb3DQEFDTBSMDEGCSqGSIb3DQEFDDAkBBBh4slRfdYVruiikaO0s0yxAgJOIDAMBggqhkiG9w0CCQUAMB0GCWCGSAFlAwQBKgQQTON0SrcE/Olkh8Q3GRHl+ICCAbAHsP80WU488xDEEMdOMZ5W4/giRJoRiJn0Hvj4Sjrdd3mdYIfiXJ8lrGFrG7UXF5cdSIJNw1/vVazmsTHoVfDaQ6byVY25LZdrGrYFewaMduXD1SR5gbkcmVxeL+qSmQA8fhO2OASIEtC5gQZba1c7gOnoepfN7bFLs+RVWMyF+FD+O1a6E3uJCFgpB9IkjyyIJ2hVB2yXVeg4i4bosW9j4fEac4LHsT65CF9gy2oLVwCZVM+gCd4OYGpJwyYjS8naYcDeF8glTNe4U9QrBfZzZJGr1R6c/3nGIWT6ayZwJ6/LOue63MpAr+aeMCqL+6sGhjebyu9WDo0VRY+QAhM2rVcLC1H5e6gNnMdUfIfiNqZ3j4WPN9CJVCkjYwC/PDBwkwfPmSiyX6tfA0PV4ICkAdVUM2LKtD03raR3Ur+t6M3MuR9+2hNwJVrznTgYBkFwFuKV3JbW9XGOew55mzJx88kUX0TV+P4pYjjgPR3YXquUthZOqQGfLsajqYa5sR10xUxyxftV4D1egHDiLjgh9GaR7UZpOptknpjTnptOf2c+e1iM/vF96xnJJTHQpVkwggE3BgkqhkiG9w0BBwGgggEoBIIBJDCCASAwggEcBgsqhkiG9w0BDAoBAqCB9zCB9DBfBgkqhkiG9w0BBQ0wUjAxBgkqhkiG9w0BBQwwJAQQmqZjM4cag8yLNkn2mx9vYgICTiAwDAYIKoZIhvcNAgkFADAdBglghkgBZQMEASoEEPFCt7mAEo3WLadHRdTUc9cEgZD4A2ESZZZj3k6vXSkaay/kS5H+P5NmKkRCzXOuvHBJXJcR0S9yjKdouCeaJT4DHqvdZoGqSks7BNNS7883+6Sli/MrYwXFg1NJKJgwBMpfJiZu0CrQpwh7QAlQIP0ZK9ZFvzDtL7y+P6+ikA0Sqk23X5q8zEJSZk+r+cykZ1AulvmXjKeCK7vzaqcqoh6cgpIxEzARBgkqhkiG9w0BCRQxBB4CAHQwQTAxMA0GCWCGSAFlAwQCAQUABCCxvT3mntLYpL1gStNbdnNLeqRfwiFO/tGDx0/gBufGBQQIl1mrufzFO0cCAggA",
        "v6" to "MIIDugIBAzCCA3AGCSqGSIb3DQEHAaCCA2EEggNdMIIDWTCCAhoGCSqGSIb3DQEHBqCCAgswggIHAgEAMIICAAYJKoZIhvcNAQcBMF8GCSqGSIb3DQEFDTBSMDEGCSqGSIb3DQEFDDAkBBBSSuUn0zPHezE2UlQz/T2dAgJOIDAMBggqhkiG9w0CCQUAMB0GCWCGSAFlAwQBKgQQXKNLk8nt99uyLlPimUzHmYCCAZDdCVW1rDQMjb/Ey/SD02Y+EGcYZCqR4nfwcUOqJfrgM/BX5piq7nv2D10PNPb8p8bxiKv5mM3Qwt2mI5MYWAmixNTohtjgRxMtFMcjoJtAiGzZYEIUAz5C6prrqsGHU4e9r6IYqSrP/KayD64XU6bqJf7yhxTr6safXWCeTGrqisI/+/b90ZRHavLF5wRcznKxjgZKRYDR19rT0MJfYrjDhcY2rruxoCfbqtLsvmm4aDNeLTvtVTO6lPOU+Zq/AvarRgsA2IRPALDYxxhCraPt3qA/XTagaWgh2F0Jv8dx6Su7q9oJGLNTrzewuUPP190lrKZzBfqf/9gY7SA3lDj+7jnYJBZRdWC/lDRRWiSYABkNcScDamSvOv+966MUbc2SsL121bUt3CQsF6jxZQQ9+xLQ/H7s/ql5bm1NdkWozMRjqpGozkFH8LwWx9KhZ38bIy9rW/mrN0vw0zYs2lFKymHJ1lYNcOYaXOxU02gIz99rBbdlojbmB9Vq4OAZ+4a+17Blv97fmZ1GSi5HyzbRMIIBNwYJKoZIhvcNAQcBoIIBKASCASQwggEgMIIBHAYLKoZIhvcNAQwKAQKggfcwgfQwXwYJKoZIhvcNAQUNMFIwMQYJKoZIhvcNAQUMMCQEEGzan6Vo42dOcZeYczOefDACAk4gMAwGCCqGSIb3DQIJBQAwHQYJYIZIAWUDBAEqBBDzvZLSqPQnv7vASVDgeE7DBIGQYW12s5xXB8Ub1MHnj4FSVVKYIrUp7eo4FWYTP90HxKdmndPjYcsETHf/HBbXQIoJksGfG5KOPxRs+V5s4vvyrr1LAK7O6C9y99heJnLmrTvSPssCbQczl5nuexf4SjbRpaSZNU6z2rMT5DG/UpmnjrhNHs1oxyFMgbUvLkcdJ4Lf5ZKWUG+FPCSN0O94Wh6fMRMwEQYJKoZIhvcNAQkUMQQeAgB0MEEwMTANBglghkgBZQMEAgEFAAQgH/3vP5RUObb05GhGtIqGxRkVb7961OUZcTMRWN4vAyIECE3QwJMoo7zHAgIIAA==",
    )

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
