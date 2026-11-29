package dev.nasawa.configlauncher.secrets

import dev.nasawa.configlauncher.secrets.AuthPlacement.Auth
import dev.nasawa.configlauncher.secrets.AuthPlacement.Placed
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** #366 RW-7: request-time auth placement. Values are made-up markers. No network, no clock. */
class AuthPlacementTest {
    @get:Rule val tmp = TemporaryFolder()
    private val cipher = TestCipher()
    private val store by lazy { SecretStore(File(tmp.root, "secrets"), cipher) }
    private val ha = "https://ha.example.com"
    private val marker = "zq9-marker-value-48151623"
    private val bearer = listOf(Auth("ha", "bearer"))

    private fun ok(p: Placed) = p as Placed.Ok

    @Test fun bearerSendsAuthorizationAndLeavesTheUrlAlone() {
        store.put("ha", ha, marker)
        val p = ok(AuthPlacement.place("https://ha.example.com/api/states/sensor.x?y=1", mapOf("Accept" to "application/json"), bearer, store))
        assertEquals("Bearer $marker", p.headers["Authorization"]); assertEquals("application/json", p.headers["Accept"])
        assertEquals("https://ha.example.com/api/states/sensor.x?y=1", p.requestUrl)
        assertFalse(marker in p.requestUrl)
    }

    @Test fun aNamedHeaderCarriesTheValueAsIs() {
        store.put("k", ha, marker)
        val p = ok(AuthPlacement.place("$ha/x", emptyMap(), listOf(Auth("k", "header", "X-Api-Key")), store))
        assertEquals(marker, p.headers["X-Api-Key"]); assertEquals("$ha/x", p.requestUrl)
    }

    @Test fun aNamedQueryParameterIsAddedAndPercentEncoded() {
        store.put("k", ha, "a b&c=d/é~-._")
        val a = listOf(Auth("k", "query", "appid"))
        assertEquals("$ha/x?appid=a%20b%26c%3Dd%2F%C3%A9~-._", ok(AuthPlacement.place("$ha/x", emptyMap(), a, store)).requestUrl)
        assertEquals("$ha/x?q=1&appid=a%20b%26c%3Dd%2F%C3%A9~-._", ok(AuthPlacement.place("$ha/x?q=1", emptyMap(), a, store)).requestUrl)
        assertEquals("$ha/x?q=1&appid=a%20b%26c%3Dd%2F%C3%A9~-._#top", ok(AuthPlacement.place("$ha/x?q=1#top", emptyMap(), a, store)).requestUrl)
        assertEquals("$ha/x?appid=a%20b%26c%3Dd%2F%C3%A9~-._", ok(AuthPlacement.place("$ha/x?", emptyMap(), a, store)).requestUrl)
        assertTrue(ok(AuthPlacement.place("$ha/x", emptyMap(), a, store)).headers.isEmpty())
    }

    @Test fun theLogUrlIsOriginAndPathOnlyAndToStringIsMasked() {
        store.put("k", ha, marker)
        val p = ok(AuthPlacement.place("$ha/x/y?q=1#f", mapOf("Accept" to "a"), listOf(Auth("k", "query", "appid"), Auth("k", "header", "X-Api-Key")), store))
        assertEquals("$ha/x/y", p.logUrl)
        assertFalse(marker in p.toString()); assertFalse(marker in p.logUrl)
    }

    @Test fun severalEntriesAllApply() {
        store.put("ha", ha, marker); store.put("k", ha, "k-marker")
        val p = ok(AuthPlacement.place("$ha/x", emptyMap(), listOf(Auth("ha", "bearer"), Auth("k", "header", "X-Api-Key"), Auth("k", "query", "key")), store))
        assertEquals("Bearer $marker", p.headers["Authorization"]); assertEquals("k-marker", p.headers["X-Api-Key"]); assertEquals("$ha/x?key=k-marker", p.requestUrl)
    }

    @Test fun aMissingSecretNeedsEntryAndNothingIsSent() {
        assertEquals(Placed.NeedsSecret("ha"), AuthPlacement.place("$ha/x", emptyMap(), bearer, store))
    }

    @Test fun aSecretForAnotherOriginIsNeverUsed() {
        store.put("ha", ha, marker)
        // Another host, port, scheme, a lookalike, userinfo and a redirect to an origin without the secret all find nothing.
        for (u in listOf("https://evil.example/x", "https://ha.example.com:8443/x", "http://ha.example.com/x", "https://ha.example.com.evil.example/x", "https://sub.ha.example.com/x"))
            assertEquals(u, Placed.NeedsSecret("ha"), AuthPlacement.place(u, emptyMap(), bearer, store))
        for (u in listOf("https://ha.example.com@evil.example/x", "ftp://ha.example.com/x", "/x", "//ha.example.com/x", "", "https://"))
            assertEquals(u, Placed.Refused, AuthPlacement.place(u, emptyMap(), bearer, store))
    }

    @Test fun aRejectedSecretIsNotSentAgainUntilReEntered() {
        store.put("ha", ha, marker); store.markRejected("ha", ha)
        assertEquals(Placed.Rejected("ha"), AuthPlacement.place("$ha/x", emptyMap(), bearer, store))
        store.put("ha", ha, "fresh-marker")
        assertEquals("Bearer fresh-marker", ok(AuthPlacement.place("$ha/x", emptyMap(), bearer, store)).headers["Authorization"])
    }

    @Test fun aRecordThatCannotOpenNeedsEntry() {
        store.put("ha", ha, marker); cipher.failOpen = true
        assertEquals(Placed.NeedsSecret("ha"), AuthPlacement.place("$ha/x", emptyMap(), bearer, store))
    }

    @Test fun aMalformedDeclarationIsRefusedBeforeAnyValueIsRead() {
        store.put("ha", ha, marker); store.put("k", ha, marker)
        val opens = cipher.opens
        val bad = listOf(
            listOf(Auth("ha", "bearer", "x")), listOf(Auth("ha", "basic")), listOf(Auth("k", "header")), listOf(Auth("k", "query")),
            listOf(Auth("k", "header", "Cookie")), listOf(Auth("k", "header", "proxy-authorization")), listOf(Auth("k", "header", "bad name")), listOf(Auth("k", "query", "1x")),
            listOf(Auth("Bad", "bearer")), listOf(Auth("ha", "bearer"), Auth("k", "header", "authorization")),            // Authorization twice
            listOf(Auth("k", "header", "X-Api-Key"), Auth("k", "header", "x-api-key")),
            listOf(Auth("k", "query", "a"), Auth("k", "query", "a")), listOf(Auth("k", "query", "q")),                     // q is in the url below
            List(5) { Auth("k", "query", "p$it") },
        )
        for (a in bad) assertEquals(a.toString(), Placed.Refused, AuthPlacement.place("$ha/x?q=1", emptyMap(), a, store))
        // A raw Authorization header plus bearer, a reserved raw header, a control character in a raw header value.
        assertEquals(Placed.Refused, AuthPlacement.place("$ha/x", mapOf("authorization" to "x"), bearer, store))
        assertEquals(Placed.Refused, AuthPlacement.place("$ha/x", mapOf("Host" to "x"), emptyList(), store))
        assertEquals(Placed.Refused, AuthPlacement.place("$ha/x", mapOf("X-A" to "a\r\nX-B: b"), emptyList(), store))
        assertEquals(opens, cipher.opens)     // no secret was opened for any of them
    }

    @Test fun anExistingQueryNameIsFoundEvenWhenPercentEncodedAndCaseMustMatch() {
        store.put("k", ha, marker)
        assertEquals(Placed.Refused, AuthPlacement.place("$ha/x?app%69d=1", emptyMap(), listOf(Auth("k", "query", "appid")), store))
        assertTrue(AuthPlacement.place("$ha/x?APPID=1", emptyMap(), listOf(Auth("k", "query", "appid")), store) is Placed.Ok)
    }

    @Test fun aControlCharacterOfTheNormalizersSetIsRefusedInALiteralHeaderValue() {
        // The same set the normalizer refuses: C0, DEL, C1, U+2028 and U+2029 (and an unpaired surrogate).
        for (c in listOf(0x00, 0x09, 0x0A, 0x1C, 0x7F, 0x80, 0x85, 0x9F, 0x2028, 0x2029))
            assertEquals("U+%04X".format(c), Placed.Refused, AuthPlacement.place("$ha/x", mapOf("X-A" to "a${c.toChar()}b"), emptyList(), store))
        assertEquals(Placed.Refused, AuthPlacement.place("$ha/x", mapOf("X-A" to "a\uD83Db"), emptyList(), store))
        assertTrue(AuthPlacement.place("$ha/x", mapOf("X-A" to "a \u00A0 é"), emptyList(), store) is Placed.Ok)
    }

    @Test fun aStoredValueWithAControlCharacterNeverReachesAHeaderBecauseItCannotBeStored() {
        for (c in listOf(0x85, 0x2028, 0x2029, 0x9F, 0x1C)) assertEquals(SecretStore.PutResult.BadValue, store.put("ha", ha, "a${c.toChar()}b"))
        assertEquals(Placed.NeedsSecret("ha"), AuthPlacement.place("$ha/x", emptyMap(), bearer, store))
    }

    @Test fun noAuthMeansNoLookupAndPlainHeaders() {
        val p = ok(AuthPlacement.place("$ha/x", mapOf("Accept" to "application/json"), emptyList(), store))
        assertEquals(mapOf("Accept" to "application/json"), p.headers); assertEquals("$ha/x", p.requestUrl)
    }
}
