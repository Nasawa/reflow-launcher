package dev.nasawa.configlauncher.card

import dev.nasawa.configlauncher.card.CardLinks.Decision
import dev.nasawa.configlauncher.card.CardLinks.Warn
import org.junit.Assert.assertEquals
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
}
