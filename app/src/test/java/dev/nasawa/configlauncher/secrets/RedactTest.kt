package dev.nasawa.configlauncher.secrets

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.URLEncoder

/** #366 RW-7, reflow-widgets.md §6.2: URLs, redirect `Location` values and exceptions are logged as origin plus path. */
class RedactTest {
    private val token = "tok-9f3a7c21-QQ+/=zz"
    private val enc = URLEncoder.encode(token, "UTF-8")

    @Test fun aUrlIsOriginPlusPath() {
        assertEquals("https://api.example.com/v1/current", Redact.url("https://api.example.com/v1/current?appid=$enc&units=metric"))
        assertEquals("https://api.example.com/v1/current", Redact.url("https://api.example.com/v1/current#frag=$enc"))
        assertEquals("https://api.example.com:8443/a/b", Redact.url("https://api.example.com:8443/a/b?x=1#y"))
        assertEquals("https://api.example.com", Redact.url("https://api.example.com?appid=$enc"))
        assertEquals("http://ha.lan:8123/api/states/x", Redact.url("http://ha.lan:8123/api/states/x"))
    }

    @Test fun userinfoNeverSurvives() {
        assertEquals("https://ha.example.com/x", Redact.url("https://user:$token@ha.example.com/x?k=v"))
        assertEquals("https://ha.example.com/x", Redact.url("https://$token@ha.example.com/x"))
        assertEquals("https://ha.example.com/x", Redact.url("https://a@b@ha.example.com/x"))
        assertEquals("https://ha.example.com/x", Redact.url("https://user:tok/with/slashes@ha.example.com/x?k=v"))
        assertEquals("https://[::1]:8080/x", Redact.url("https://u@[::1]:8080/x?k=v"))
    }

    @Test fun anAtInThePathStaysInThePathAndNothingAfterItLeaks() {
        // The authority alone loses userinfo, so an `@` later in the path is just path: origin plus path, no query, no fragment.
        assertEquals("https://ha.example.com/users/@me/x", Redact.url("https://ha.example.com/users/@me/x?k=$enc#f=$enc"))
        assertEquals("https://ha.example.com/@a@b/c", Redact.url("https://ha.example.com/@a@b/c?token=$enc"))
        for (raw in listOf("https://ha.example.com/users/@me?token=$enc", "https://ha.example.com/@me#$enc", "https://user:tok-abc123@ha.example.com/@me?k=$enc")) {
            val out = Redact.url(raw)
            assertFalse(out, out.contains(token) || out.contains(enc) || out.contains("?") || out.contains("#") || out.contains("user:") || out.contains("tok-abc123"))
            assertTrue(out, out.startsWith("https://ha.example.com/"))
        }
    }

    @Test fun anUnparseableAddressFallsBackToTheConservativeCut() {
        // A space or a slash inside the userinfo makes java.net.URI refuse it; the last-@ cut still drops the userinfo.
        assertEquals("https://ha.example.com/x", Redact.url("https://user:$token @ha.example.com/x?k=v"))
        assertEquals("https://ha.example.com/x", Redact.url("https://user:tok/with/slashes@ha.example.com/x?k=v"))
    }

    @Test fun aRelativeRedirectKeepsItsPathOnly() {
        assertEquals("/next", Redact.url("/next?appid=$enc"))
        assertEquals("/a/b", Redact.url("/a/b#x"))
        assertEquals("/", Redact.url("/"))
    }

    @Test fun anythingElseIsAPlaceholderNeverEchoed() {
        for (raw in listOf("", "not a url", token, "//host/x?k=$enc", "https://", "https://@/x", "x?k=$enc", "Bearer $token"))
            assertEquals(raw, "[unreadable address]", Redact.url(raw))
    }

    @Test fun textLosesTheSecretRawAndEncodedAndEveryUrlLosesItsQuery() {
        val v = SecretValue(token)
        val msg = "GET https://api.example.com/v1/current?appid=$enc failed: header Authorization: Bearer $token, " +
            "redirect to http://other.example/x?k=1#f (key $enc)"
        val out = Redact.text(msg, listOf(v))
        assertFalse(out, out.contains(token)); assertFalse(out, out.contains(enc))
        assertTrue(out, out.contains("https://api.example.com/v1/current "))
        assertTrue(out, out.contains("http://other.example/x "))
        assertFalse(out, out.contains("?")); assertFalse(out, out.contains("#f"))
        assertTrue(out, out.contains("Bearer [redacted]"))
        assertEquals("plain text", Redact.text("plain text", listOf(v)))
        assertEquals("", Redact.text("", listOf(SecretValue(""))))
    }

    @Test fun aThrowableIsOneSafeLineWithNoRawMessage() {
        val v = SecretValue(token)
        val e = IOException("unexpected end of https://api.example.com/v1?appid=$enc (Bearer $token)",
            IllegalStateException("cause: redirect Location: https://x.example/p?k=$enc"))
        val line = Redact.throwable(e, listOf(v))
        assertFalse(line, line.contains(token)); assertFalse(line, line.contains(enc)); assertFalse(line, line.contains("?"))
        assertTrue(line, line.startsWith("IOException: unexpected end of https://api.example.com/v1 "))
        assertTrue(line, line.contains(" <- IllegalStateException: "))
        assertFalse(line, line.contains("\n"))
        assertEquals("IOException", Redact.throwable(IOException()))
    }

    @Test fun aSelfCausedThrowableTerminates() {
        val e = object : Exception("x") { override val cause: Throwable get() = this }
        assertTrue(Redact.throwable(e).endsWith(": x"))   // an anonymous class has no simple name: its full name is used, and no loop
    }
}
