package dev.nasawa.configlauncher.config

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale

/**
 * #369 RW-9b (Archimedes's rulings 1 and 3): what a data or fetch string may draw, and how a token is put inside a tap URL. Pure.
 */
class BindingsFetchRulesTest {
    private fun env(data: String? = null, fetch: String? = null) = Bindings.Env(
        now = Instant.parse("2026-11-28T16:38:00Z"), zone = ZoneOffset.UTC, locale = Locale.US, is24Hour = true,
        data = data?.let { Json.parseToJsonElement(it).jsonObject },
        fetch = fetch?.let { mapOf("usage" to Json.parseToJsonElement(it).jsonObject) } ?: emptyMap(),
    )
    private fun obj(vararg kv: Pair<String, String>) = JsonObject(kv.associate { (k, v) -> k to kotlinx.serialization.json.JsonPrimitive(v) }).toString()

    // ---- ruling 3: display sanitizing ----

    @Test fun everyC0AndC1ControlAndTheLineSeparatorsBecomeOneSpace() {
        val controls = (0x00..0x1F).map { it.toChar() } + (0x7F..0x9F).map { it.toChar() } + listOf('\u2028', '\u2029')
        for (c in controls) {
            val body = obj("v" to "a${c}b")
            for (e in listOf(env(data = body), env(fetch = body))) {
                val tok = if (e.data != null) "{data:v}" else "{fetch:usage.v}"
                assertEquals("U+%04X in $tok".format(c.code), "a b", Bindings.expand(tok, e).text)
            }
        }
        // one space for each character, not one for a run
        assertEquals("a  b", Bindings.expand("{data:v}", env(data = obj("v" to "a\r\nb"))).text)
        assertEquals("   ", Bindings.expand("{fetch:usage.v}", env(fetch = obj("v" to "\n\t\u0085"))).text)
    }

    @Test fun theBidiEmbeddingsOverridesAndIsolatesAreRemovedAndTheMarksStay() {
        val gone = ('\u202A'..'\u202E') + ('\u2066'..'\u2069')
        for (c in gone) for (tok in listOf("{data:v}" to env(data = obj("v" to "a${c}b")), "{fetch:usage.v}" to env(fetch = obj("v" to "a${c}b")))) {
            assertEquals("U+%04X in ${tok.first}".format(c.code), "ab", Bindings.expand(tok.first, tok.second).text)
        }
        // an override that would flip the rest of the line is cut out of a longer string
        assertEquals("txt.exe", Bindings.expand("{fetch:usage.v}", env(fetch = obj("v" to "txt.\u202Eexe"))).text)
        // LRM and RLM are kept: they are the marks a right-to-left name needs
        assertEquals("a\u200Eb\u200Fc", Bindings.expand("{data:v}", env(data = obj("v" to "a\u200Eb\u200Fc"))).text)
    }

    @Test fun aStringOfNothingButRemovedCharactersIsEmptyAndNotDrawn() {
        val v = Bindings.expand("{data:v}", env(data = obj("v" to "\u202E\u2066")))
        assertTrue(v.empty)
        assertEquals("fallback is not used for a present value", "", Bindings.expand("{data:v|default:fallback}", env(data = obj("v" to "\u202E"))).text)
    }

    @Test fun ordinaryTextNumbersAndTheTemplatesOwnLiteralsAreNotTouched() {
        assertEquals("Grüße 日本語 😀 a b", Bindings.expand("{data:v}", env(data = obj("v" to "Grüße 日本語 😀 a b"))).text)
        assertEquals("79", Bindings.expand("{fetch:usage.n|round}", env(fetch = """{"n":79.43}""")).text)
        // the author's own text is the author's: sanitizing is for values that came from outside
        assertEquals("a\u202Eb", Bindings.expand("a\u202Eb", env()).text)
    }

    @Test fun theSameRuleAppliesInsideALongerTemplateAndAfterAFormatter() {
        assertEquals("Now: a b!", Bindings.expand("Now: {data:v}!", env(data = obj("v" to "a\nb"))).text)
        assertEquals("a b", Bindings.expand("{fetch:usage.v|default:x}", env(fetch = obj("v" to "a\u0000b"))).text)
    }

    // ---- ruling 1: percent-encoding in a tap URL ----

    @Test fun percentEncodeKeepsOnlyTheRfc3986UnreservedSet() {
        val unreserved = (('A'..'Z') + ('a'..'z') + ('0'..'9') + listOf('-', '.', '_', '~')).joinToString("")
        assertEquals(unreserved, Bindings.percentEncode(unreserved))
        assertEquals("%20%21%22%23%24%25%26%27%28%29%2A%2B%2C%2F%3A%3B%3C%3D%3E%3F%40%5B%5C%5D%5E%60%7B%7C%7D", Bindings.percentEncode(" !\"#$%&'()*+,/:;<=>?@[\\]^`{|}"))
        assertEquals("%C3%A9", Bindings.percentEncode("é")); assertEquals("%E2%80%94", Bindings.percentEncode("—")); assertEquals("%F0%9F%98%80", Bindings.percentEncode("😀"))
        assertEquals("%00%0A%7F", Bindings.percentEncode("\u0000\n\u007F"))
        assertEquals("", Bindings.percentEncode(""))
    }

    @Test fun aTokenInsideALongerUrlIsEncodedAsAComponent() {
        val e = env(data = obj("p" to "a b/c?d#e", "n" to "x&y=1", "h" to "evil.example/x"))
        assertEquals("https://s.example/a%20b%2Fc%3Fd%23e", Bindings.expandUrl("https://s.example/{data:p}", e).text)
        assertEquals("https://s.example/s?q=x%26y%3D1&r=a%20b%2Fc%3Fd%23e", Bindings.expandUrl("https://s.example/s?q={data:n}&r={data:p}", e).text)
        // a value can't reach the host, so a missing slash can't turn it into another site
        assertEquals("https://evil.example%2Fx.s.example/", Bindings.expandUrl("https://{data:h}.s.example/", e).text)
        // the author's own literal text is left as written
        assertEquals("https://s.example/a b?x=1#top%20", Bindings.expandUrl("https://s.example/a b?x=1#top%20", e).text)
    }

    @Test fun aFormattedTokenIsEncodedAfterItsFormatter() {
        assertEquals("https://s.example/79", Bindings.expandUrl("https://s.example/{data:n|round}", env(data = """{"n":79.43}""")).text)
        assertEquals("https://s.example/1.5", Bindings.expandUrl("https://s.example/{data:n}", env(data = """{"n":1.5}""")).text)
        assertEquals("https://s.example/x%20y", Bindings.expandUrl("https://s.example/{data:n|default:x y}", env(data = "{}")).text)
    }

    @Test fun aTokenThatIsTheWholeUrlStaysRawForTheHostRulesToJudge() {
        val url = "https://s.example/a b?q=1&r=%41#frag"
        val u = Bindings.expandUrl("{data:u}", env(data = obj("u" to url)))
        assertEquals(url, u.text); assertFalse(u.missing); assertFalse(u.empty)
        assertEquals(url, Bindings.expandUrl("{fetch:usage.u}", env(fetch = obj("u" to url))).text)
    }

    @Test fun aUrlTokenIsNotDisplaySanitizedBecauseEncodingAlreadyDefangsIt() {
        assertEquals("https://s.example/a%0Ab%E2%80%AEc", Bindings.expandUrl("https://s.example/{data:v}", env(data = obj("v" to "a\nb\u202Ec"))).text)
    }

    @Test fun aValueThatIsTheDashIsAValueNotAMissingTokenInsideALongerUrl() {
        // RW-10 nit (d): only a token with no value is missing. A fetched or file string that is exactly `—` is a value, and a `default:` that is `—` fills the gap.
        val e = env(data = obj("dash" to "—", "p" to "x"), fetch = obj("dash" to "—"))
        for (t in listOf("https://s.example/{data:dash}", "https://s.example/{fetch:usage.dash}", "https://s.example/{data:p}/{data:dash}", "https://s.example/p?q={data:dash}&r={fetch:usage.dash}",
            "https://s.example/{data:nope|default:—}", "https://s.example/{fetch:usage.nope|default:—}")) {
            val u = Bindings.expandUrl(t, e)
            assertFalse(t, u.missing); assertFalse(t, u.empty)
        }
        assertEquals("https://s.example/%E2%80%94", Bindings.expandUrl("https://s.example/{data:dash}", e).text)
        assertEquals("https://s.example/x/%E2%80%94", Bindings.expandUrl("https://s.example/{data:p}/{data:dash}", e).text)
        assertEquals("https://s.example/%E2%80%94", Bindings.expandUrl("https://s.example/{fetch:usage.nope|default:—}", e).text)
        // The whole-URL token stays raw, and a value that is `—` there is still a value (it will fail the URL checks, not the missing one).
        assertFalse(Bindings.expandUrl("{data:dash}", e).missing)
        assertEquals("—", Bindings.expandUrl("{data:dash}", e).text)
        // A token with no value is still missing, next to a dash value or alone, and the number round trip is untouched.
        assertTrue(Bindings.expandUrl("https://s.example/{data:dash}/{data:nope}", e).missing)
        assertTrue(Bindings.expandUrl("https://s.example/{fetch:usage.nope}", e).missing)
        assertTrue(Bindings.expandUrl("{data:nope}", e).missing)
        assertTrue("a rounding of a non-number has no value", Bindings.expandUrl("https://s.example/{data:dash|round}", e).missing)
    }

    @Test fun aMissingOrEmptyTokenInAUrlIsReportedAndALiteralDashIsJustACharacter() {
        val e = env(data = obj("blank" to "", "p" to "x"))
        for (t in listOf("https://s.example/{data:nope}", "{data:nope}", "https://s.example/{data:nope}/{data:p}", "https://s.example/{fetch:usage.nope}")) {
            assertTrue(t, Bindings.expandUrl(t, e).missing)
        }
        assertTrue(Bindings.expandUrl("{data:blank}", e).empty)
        assertFalse("a default fills it", Bindings.expandUrl("https://s.example/{data:nope|default:d}", e).missing)
        for (t in listOf("https://s.example/a—b", "https://s.example/—", "https://s.example/{data:p}—")) assertFalse(t, Bindings.expandUrl(t, e).missing)
        assertTrue("an unparseable template is no value", Bindings.expandUrl("https://s.example/{data:", e).missing)
    }

    @Test fun aTokenIsTheWholeUrlOnlyWhenTheTemplateIsExactlyThatOneToken() {
        val e = env(data = obj("rest" to "evil.example/path?q=1", "host" to "evil.example", "u" to "https://s.example/a?b=c"))
        // `https://{data:rest}`: a token after a literal is a partial one, so its `/` and `?` are encoded and it can't become another site's path
        assertEquals("https://evil.example%2Fpath%3Fq%3D1", Bindings.expandUrl("https://{data:rest}", e).text)
        // a host token: encoded, the dot is unreserved and stays
        assertEquals("https://evil.example/p", Bindings.expandUrl("https://{data:host}/p", e).text)
        assertEquals("https://a%2Fb.example/p", Bindings.expandUrl("https://{data:h2}/p", env(data = obj("h2" to "a/b.example"))).text)
        // a token at the start or the end of a longer template is partial too, and so is a token with any literal text next to it
        assertEquals("https%3A%2F%2Fs.example%2Fa%3Fb%3Dc/tail", Bindings.expandUrl("{data:u}/tail", e).text)
        assertEquals("xhttps%3A%2F%2Fs.example%2Fa%3Fb%3Dc", Bindings.expandUrl("x{data:u}", e).text)
        assertEquals("https://x.example/https%3A%2F%2Fs.example%2Fa%3Fb%3Dc", Bindings.expandUrl("https://x.example/{data:u}", e).text)
        // two tokens, even with no literal between them: neither is the whole template
        assertEquals("https%3A%2F%2Fs.example%2Fa%3Fb%3Dchttps%3A%2F%2Fs.example%2Fa%3Fb%3Dc", Bindings.expandUrl("{data:u}{data:u}", e).text)
        // exactly one token: raw
        assertEquals("https://s.example/a?b=c", Bindings.expandUrl("{data:u}", e).text)
    }
}
