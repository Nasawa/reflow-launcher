package dev.nasawa.configlauncher.card

import dev.nasawa.configlauncher.card.CardLinks.Decision
import dev.nasawa.configlauncher.card.CardLinks.Warn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CardLinksTest {
    private val path = "elements[0].layouts.4x3[0].tap"
    private fun decide(url: String, source: String? = "status.example.com", allowed: Set<String> = emptySet()): Decision =
        CardLinks.decide("{data:u}", CardFixtures.env("""{"u":${kotlinx.serialization.json.JsonPrimitive(url)}}"""), path, source) { it in allowed }

    private fun refused(url: String): Decision.Refused = decide(url) as Decision.Refused

    // ---- failing rows (reflow-widgets.md §5.1): each is refused with warn_tap_scheme and never opens

    @Test fun intentIsRefusedWithWarnTapScheme() = scheme("intent://scan/#Intent;scheme=zxing;end", "intent")
    @Test fun javascriptIsRefusedWithWarnTapScheme() = scheme("javascript:alert(1)", "javascript")
    @Test fun fileIsRefusedWithWarnTapScheme() = scheme("file:///sdcard/x.html", "file")
    @Test fun contentIsRefusedWithWarnTapScheme() = scheme("content://com.example.provider/x", "content")
    @Test fun androidAppIsRefusedWithWarnTapScheme() = scheme("android-app://com.example.app/https/example.com", "android-app")
    @Test fun dataIsRefusedWithWarnTapScheme() = scheme("data:text/html,<b>x</b>", "data")
    @Test fun schemeRelativeIsRefusedWithWarnTapScheme() = scheme("//example.com/path", "")
    @Test fun schemeIsCaseInsensitive() = scheme("JavaScript:alert(1)", "javascript")

    private fun scheme(url: String, shown: String) {
        val r = refused(url)
        assertEquals(Warn.Scheme, r.warn)
        assertEquals("warn_tap_scheme", r.warn.code)
        assertEquals(CardLinks.Snackbar.Blocked, r.snackbar)
        assertEquals("$path: the tap link uses \"$shown:\", which widgets can't open, so the tap was ignored. Use https or http.", r.warning)
    }

    @Test fun userInfoIsBlockedWithItsOwnWarning() {
        val r = refused("https://status.example.com@evil.example.net/")
        assertEquals(Warn.Userinfo, r.warn)
        assertEquals(CardLinks.Snackbar.Blocked, r.snackbar)
        assertEquals("$path: the tap link has a user name or password in it, so the tap was ignored.", r.warning)
        assertEquals(Warn.Userinfo, refused("http://user:pw@nas.example/").warn)
    }

    @Test fun missingPathOrEmptyValueIsEmpty() {
        val missing = CardLinks.decide("{data:nope}", CardFixtures.env("""{}"""), path, "status.example.com") { false } as Decision.Refused
        assertEquals(Warn.Empty, missing.warn)
        assertEquals(CardLinks.Snackbar.Empty, missing.snackbar)
        assertEquals("$path: the tap link {data:nope} has no value, so the tap was ignored.", missing.warning)
        assertEquals(Warn.Empty, refused("").warn)
        assertEquals(Warn.Empty, refused("   ").warn)
    }

    @Test fun notAWebAddressIsWarnTapHostAndTreatedLikeEmpty() {
        for (bad in listOf("https:///path", "https://", "https://exa mple.com/", "https://-bad-.example/", "https://example.com:99999/")) {
            val r = refused(bad)
            assertEquals(bad, Warn.Host, r.warn)
            assertEquals(CardLinks.Snackbar.Empty, r.snackbar)
        }
        assertEquals("$path: the tap link \"https://\" isn't a valid web address, so the tap was ignored.", refused("https://").warning)
    }

    @Test fun sourceMatchOpensStraightAway() {
        val d = decide("https://status.example.com/blog/post-1")
        assertEquals(Decision.Open("https://status.example.com/blog/post-1"), d)
    }

    @Test fun sourceMatchIsCaseInsensitiveAndIdna() {
        assertTrue(decide("HTTPS://Status.Example.COM/x") is Decision.Open)
        assertTrue(decide("https://bücher.example/x", source = "xn--bcher-kva.example") is Decision.Open)
    }

    @Test fun noImpliedSubdomainsAndNoSuffixTricks() {
        assertTrue(decide("https://example.com/", source = "status.example.com") is Decision.Confirm)
        assertTrue(decide("https://status.example.com.evil.example.net/") is Decision.Confirm)
        assertTrue(decide("https://a.status.example.com/") is Decision.Confirm)
    }

    @Test fun httpToAnHttpsOnlySourceIsConfirmedNeverSilentlyDowngraded() {
        val c = decide("http://status.example.com/") as Decision.Confirm
        assertTrue(c.http)
        assertEquals("http://status.example.com", c.alwaysLabel)
    }

    @Test fun anotherPortIsNotTheSource() {
        assertTrue(decide("https://status.example.com:8443/") is Decision.Confirm)
        assertTrue(decide("https://status.example.com:443/") is Decision.Open)
    }

    @Test fun otherHostsAskEveryTimeWithTheRealHost() {
        val c = decide("https://news.example.org/2026/10/post?id=42") as Decision.Confirm
        assertEquals("news.example.org", c.host)
        assertEquals("news.example.org", c.alwaysLabel)
        assertEquals("https://news.example.org", c.alwaysOrigin)
        assertEquals(false, c.http)
    }

    @Test fun lookalikeShowsPunycode() {
        val c = decide("https://ex\u0430mple.com/") as Decision.Confirm // Cyrillic a
        assertTrue(c.host, c.host.startsWith("xn--"))
    }

    @Test fun alwaysAllowedSiteOpensSilently() {
        assertTrue(decide("https://news.example.org/x", allowed = setOf("https://news.example.org")) is Decision.Open)
        // http is a different origin from the https one the user approved.
        assertTrue(decide("http://news.example.org/x", allowed = setOf("https://news.example.org")) is Decision.Confirm)
        assertTrue(decide("http://nas.example/status", allowed = setOf("http://nas.example")) is Decision.Open)
    }

    @Test fun httpSheetChecksboxReadsHttpHost() {
        val c = decide("http://nas.example/status", source = null) as Decision.Confirm
        assertEquals("http://nas.example", c.alwaysLabel)
        assertEquals("http://nas.example", c.alwaysOrigin)
        assertTrue(c.http)
    }

    @Test fun zeroWidthAndBidiCharactersAreStripped() {
        assertTrue(decide("https://status.example.com\u200B/x") is Decision.Open)
    }

    @Test fun truncationNeverCutsSchemeOrHostAndKeepsTheEnd() {
        val url = "https://news.example.org/2026/10/a-very-long-article-title-that-goes-on/post?id=42"
        val t = CardLinks.truncate(url, 40)
        assertTrue(t, t.startsWith("https://news.example.org/"))
        assertTrue(t, t.endsWith("post?id=42"))
        assertTrue(t, "…" in t)
        assertEquals("https://news.example.org", CardLinks.truncate("https://news.example.org", 10))
        assertEquals("https://a.example/x", CardLinks.truncate("https://a.example/x", 40))
    }

    // ---- #369 RW-9b: tokens inside a URL, the literal dash, and a host written with a trailing dot ----

    private fun tpl(template: String, data: String, source: String? = "status.example.com", allowed: Set<String> = emptySet()): Decision =
        CardLinks.decide(template, CardFixtures.env(data), path, source) { it in allowed }

    @Test fun aPartialTokenIsPercentEncodedAtTapTimeAndAWholeTokenStaysRaw() {
        val data = """{"id":"a b/c?d#e","u":"https://status.example.com/raw path?x=1&y=%41"}"""
        assertEquals(Decision.Open("https://status.example.com/d/a%20b%2Fc%3Fd%23e"), tpl("https://status.example.com/d/{data:id}", data))
        // the whole value is the answer's own URL: not encoded, judged by the host rules
        assertEquals(Decision.Open("https://status.example.com/raw path?x=1&y=%41"), tpl("{data:u}", data))
    }

    @Test fun aValueInsideAUrlCannotAddAHostUserInfoQueryOrFragment() {
        val data = """{"v":"x@evil.example/","q":"1&admin=true#top","h":"evil.example/"}"""
        assertEquals(Decision.Open("https://status.example.com/s?q=1%26admin%3Dtrue%23top"), tpl("https://status.example.com/s?q={data:q}", data))
        // `@` in a value is encoded, so it is not user info
        assertEquals(Decision.Open("https://status.example.com/x%40evil.example%2F"), tpl("https://status.example.com/{data:v}", data))
        // in the host position the encoded value is not a host at all
        val r = tpl("https://{data:h}.status.example.com/", data) as Decision.Refused
        assertEquals(Warn.Host, r.warn)
        // a whole-token URL with user info is still refused by the Q-D5 rule
        assertEquals(Warn.Userinfo, (tpl("{data:u}", """{"u":"https://status.example.com@evil.example/"}""") as Decision.Refused).warn)
    }

    @Test fun aLiteralDashInTheUrlIsNotAMissingValue() {
        assertEquals(Decision.Open("https://status.example.com/a—b"), tpl("https://status.example.com/a—b", "{}"))
        assertEquals(Decision.Open("https://status.example.com/p/—"), tpl("https://status.example.com/p/—", "{}"))
        // a token with no value still is
        for (t in listOf("{data:nope}", "https://status.example.com/{data:nope}")) {
            val r = tpl(t, "{}") as Decision.Refused
            assertEquals(t, Warn.Empty, r.warn); assertEquals(CardLinks.Snackbar.Empty, r.snackbar)
        }
        // and so is an empty one
        assertEquals(Warn.Empty, (tpl("{data:b}", "{\"b\":\"\"}") as Decision.Refused).warn)
    }

    @Test fun aHostWithATrailingDotNeverMatchesTheSourceOrAnAlwaysAllowEntryAndIsAskedAbout() {
        val c = tpl("https://status.example.com./x", "{}") as Decision.Confirm
        assertEquals("status.example.com", c.host)
        assertTrue("not opened silently though it names the card's own source", tpl("https://status.example.com./x", "{}") is Decision.Confirm)
        assertTrue(tpl("https://news.example.org./x", "{}", source = null, allowed = setOf("https://news.example.org")) is Decision.Confirm)
        // the same names without the dot are unchanged
        assertTrue(tpl("https://status.example.com/x", "{}") is Decision.Open)
        assertTrue(tpl("https://news.example.org/x", "{}", source = null, allowed = setOf("https://news.example.org")) is Decision.Open)
        // more than one dot is not a host
        assertEquals(Warn.Host, (tpl("https://status.example.com../x", "{}") as Decision.Refused).warn)
    }

    @Test fun onlyAnExactlyOneTokenTemplateIsTakenRawAsAWholeUrl() {
        // `https://{data:rest}`: the value's `/` is encoded, so it is one host label, not a host plus a path
        val rest = tpl("https://{data:rest}", """{"rest":"status.example.com/admin"}""")
        assertEquals(Warn.Host, (rest as Decision.Refused).warn)             // `status.example.com%2Fadmin` isn't a host
        // a host token: the dot stays, the name is judged like any other host
        assertEquals(Decision.Open("https://status.example.com/p"), tpl("https://{data:host}/p", """{"host":"status.example.com"}"""))
        val other = tpl("https://{data:host}/p", """{"host":"evil.example"}""") as Decision.Confirm
        assertEquals("evil.example", other.host)
        // a value that tries to bring its own userinfo or path into the host position can't
        assertEquals(Warn.Host, (tpl("https://{data:host}/p", """{"host":"x@evil.example"}""") as Decision.Refused).warn)
        // exactly one token: the answer's own URL, raw
        assertEquals(Decision.Open("https://status.example.com/a?b=c"), tpl("{data:u}", """{"u":"https://status.example.com/a?b=c"}"""))
    }

    @Test fun spokenHostIsTheCanonicalHostNeverPathOrQuery() {
        val env = CardFixtures.env()
        assertEquals("metrics.example.com", CardLinks.spokenHost("https://metrics.example.com/path?q=1#frag", env))
        assertEquals("status.example.org", CardLinks.spokenHost("https://status.example.org/", env))
        assertEquals("example.com", CardLinks.spokenHost("http://EXAMPLE.com:8080/x", env))
    }

    @Test fun spokenHostExpandsAUrlTemplate() {
        val env = CardFixtures.env("""{"u":"https://metrics.example.com/post/1"}""")
        assertEquals("metrics.example.com", CardLinks.spokenHost("{data:u}", env))
    }

    @Test fun spokenHostIsNullWhenTheHostCannotBeShown() {
        val env = CardFixtures.env()
        assertNull(CardLinks.spokenHost("not a url", env))
        assertNull(CardLinks.spokenHost("javascript:alert(1)", env))
        assertNull(CardLinks.spokenHost("{data:missing}", CardFixtures.env("{}")))
    }

    @Test fun spokenHostOmitsUserinfoPathAndQueryAndUsesPunycode() {
        val env = CardFixtures.env()
        // Grace's probes: these already behave correctly; pin them so a regression fails the test.
        val withSecret = CardLinks.spokenHost("https://user:s3cret@metrics.example.com/path?q=1#frag", env)
        assertEquals("metrics.example.com", withSecret)
        assertFalse("userinfo must not be spoken: $withSecret", withSecret!!.contains("user") || withSecret.contains("s3cret") || "@" in withSecret)
        assertFalse("path must not be spoken: $withSecret", "/" in withSecret)
        assertFalse("query must not be spoken: $withSecret", "?" in withSecret)
        assertEquals("xn--mnchen-3ya.example.com", CardLinks.spokenHost("https://münchen.example.com/status", env))
        assertEquals("192.168.1.5", CardLinks.spokenHost("http://192.168.1.5/health?x=1", env))
        assertEquals("nas.local", CardLinks.spokenHost("http://nas.local/status", env))
        assertNull(CardLinks.spokenHost("https://[2001:db8::1]/metrics", env))
        assertNull(CardLinks.spokenHost("https://[::1]/", env))
    }
}
