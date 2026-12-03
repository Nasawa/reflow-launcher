package dev.nasawa.configlauncher.consent

import dev.nasawa.configlauncher.fetch.HttpSecretAcks
import dev.nasawa.configlauncher.fetch.HttpSecretPrompts
import dev.nasawa.configlauncher.secrets.SecretEntry
import dev.nasawa.configlauncher.secrets.SecretStore
import dev.nasawa.configlauncher.secrets.TestCipher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** RW-10: what the consent screens do with secrets: entry, Forget, the http OK follow-on, and the row and card states. Level 7 unless a test says otherwise; no clock is read. */
class SecretActionsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val https = "https://ha.example.com:443"
    private val http = "http://192.168.1.5:80"
    private val marker = "zq9-marker-value"

    private val store by lazy { SecretStore(tmp.newFolder(), TestCipher()) }
    private val acks = HttpSecretAcks(null)
    private val prompts by lazy { HttpSecretPrompts(acks) }
    private fun actions(level: Int = 7) = SecretActions(store, acks, prompts, level)

    private fun line(n: String, o: String) = Consent.secretLine(n, o)

    // ---- the row's state ----

    @Test fun aRowIsSavedMissingRejectedOrWaitingAndMissingWinsOverTheRest() {
        val a = actions()
        assertEquals(SecretStates.State.Missing, a.state("ha", https))
        store.put("ha", https, marker); assertEquals(SecretStates.State.Saved, a.state("ha", https))
        store.markRejected("ha", https); assertEquals(SecretStates.State.Rejected, a.state("ha", https))
        store.put("ha", https, marker); assertEquals("a re-enter clears the flag", SecretStates.State.Saved, a.state("ha", https))
        store.put("k", http, marker); assertEquals(SecretStates.State.Waiting, a.state("k", http))
        acks.acknowledge("k", http); assertEquals(SecretStates.State.Saved, a.state("k", http))
        assertEquals("no value: not waiting for the OK yet", SecretStates.State.Missing, a.state("none", http))
    }

    @Test fun theCardStatusIsTheWorstOfItsSecretsAndNullWhenAllIsWell() {
        val a = actions(); val lines = listOf("data.file", line("ha", https), line("k", http))
        assertEquals(SecretStates.CardStatus.Missing, a.cardStatus(lines))
        store.put("ha", https, marker); store.put("k", http, marker)
        assertEquals(SecretStates.CardStatus.HttpWaiting, a.cardStatus(lines))
        store.markRejected("ha", https); assertEquals("rejected outranks waiting", SecretStates.CardStatus.Rejected, a.cardStatus(lines))
        store.put("ha", https, marker); acks.acknowledge("k", http); assertNull(a.cardStatus(lines))
        assertNull("a card with no secret has no status", a.cardStatus(listOf("data.file", "net.fetch $https")))
    }

    // ---- Forget secret ----

    @Test fun forgetDeletesTheValueAndTheOkForThatOneNameAndOriginOnly() {
        val a = actions()
        store.put("k", http, marker); acks.acknowledge("k", http)
        store.put("k", https, marker); store.put("other", http, marker); acks.acknowledge("other", http)
        assertTrue(a.forget("k", http))
        assertFalse(store.has("k", http)); assertFalse(acks.isAcknowledged("k", http))
        assertTrue("same name, other origin", store.has("k", https)); assertTrue(store.has("other", http)); assertTrue(acks.isAcknowledged("other", http))
        assertFalse("nothing stored: false, and still no error", a.forget("k", http))
    }

    @Test fun forgetLeavesTheApprovalAlwaysAllowAndTurnOffAlone() {
        val c = ConsentStore(tmp.newFolder(), clock = { 7L }, featureLevel = 7)
        val cfgText = """{"schemaVersion":1,"grid":{"columns":4,"rows":6},"pages":[{"id":"home","items":[]}],"elements":[{"id":"w-1","type":"card","requires":7,"page":"home","x":0,"y":0,"w":2,"h":2,"capabilities":[{"kind":"net.fetch","origins":["https://ha.example.com"],"secrets":["ha"]}],"layouts":{"2x2":[{"type":"text","text":"hi"}]}}]}"""
        val cfg = (dev.nasawa.configlauncher.config.ConfigCodec.decode(cfgText, featureLevel = 7) as dev.nasawa.configlauncher.config.ParseResult.Ok).config
        c.settle(cfg); c.allow("w-1", c.report(cfg).single().lines, cfg); c.alwaysAllow("w-1", "https://x.example")
        store.put("ha", https, marker)
        val before = c.entry("w-1")
        actions().forget("ha", https)
        assertEquals("no History row, no ceiling or always-allow change", before, c.entry("w-1"))
        assertEquals(setOf(https), c.approvedOrigins("w-1"))
    }

    // ---- entering ----

    @Test fun savingFromTheReEnterSheetStoresClearsRejectedAndReportsClose() {
        val a = actions(); store.put("ha", https, "old"); store.markRejected("ha", https)
        val req = a.request("ha", https, "Example Co")
        assertEquals(SecretEntry.Reason.Rejected, req.reason)
        assertEquals(SecretEntry.Next.ShowEmpty, a.save(req, "   ")); assertEquals(SecretEntry.Next.ShowControl, a.save(req, "a\u0001b"))
        assertEquals(SecretStates.State.Rejected, a.state("ha", https))
        assertEquals(SecretEntry.Next.Close, a.save(req, "new")); assertEquals(SecretStates.State.Saved, a.state("ha", https))
        assertEquals(SecretEntry.Reason.Missing, a.request("zz", https, "Example Co").reason)
    }

    @Test fun typedValuesOnAllowAreAllOrNothingAndAnEmptyFieldIsNoError() {
        val a = actions(); val k1 = "ha" to https; val k2 = "k" to https; val k3 = "z" to http
        // One bad value: nothing at all is stored, and the map says which.
        val bad = a.saveTyped(mapOf(k1 to marker, k2 to "a\nb", k3 to ""))
        assertEquals(mapOf(k2 to SecretEntry.Next.ShowControl), bad); assertFalse(store.has("ha", https)); assertFalse(store.has("k", https))
        assertEquals(mapOf(k2 to SecretEntry.Next.ShowTooLong), a.saveTyped(mapOf(k1 to marker, k2 to "x".repeat(4097))))
        assertFalse(store.has("ha", https))
        // Fixed, with one left empty: the filled ones are stored, the empty one waits, and no error comes back.
        assertEquals(emptyMap<Any, Any>(), a.saveTyped(mapOf(k1 to marker, k2 to "ok", k3 to "")))
        assertTrue(store.has("ha", https)); assertTrue(store.has("k", https)); assertFalse(store.has("z", http))
        // Spaces alone count as empty here too: Allow still approves, the widget waits.
        assertEquals(emptyMap<Any, Any>(), a.saveTyped(mapOf(k3 to "   "))); assertFalse(store.has("z", http))
    }

    @Test fun nothingTypedMeansNothingStoredOrChanged() {
        val a = actions(); store.put("ha", https, marker)
        assertEquals(emptyMap<Any, Any>(), a.saveTyped(emptyMap())); assertEquals(emptyMap<Any, Any>(), a.saveTyped(mapOf(("ha" to https) to "")))
        assertEquals(SecretStates.State.Saved, a.state("ha", https))
    }

    // ---- the http OK follow-on ----

    @Test fun afterAllowAsksOneSheetPerHttpSecretLineWithNoOkInLineOrderAndNeverForHttps() {
        val a = actions()
        val n = a.afterAllow("Example Co", listOf("data.file", "net.fetch $http", line("ha", https), line("a", http), line("b", http), line("c", "http://10.0.0.2:80")))
        assertEquals(3, n)
        assertEquals(HttpSecretPrompts.Prompt("Example Co", "a", http), prompts.current.value)
        prompts.cancel(); assertEquals("Cancel leaves that row waiting and moves on", HttpSecretPrompts.Prompt("Example Co", "b", http), prompts.current.value)
        assertFalse(acks.isAcknowledged("a", http))
        prompts.send(); assertTrue(acks.isAcknowledged("b", http)); assertEquals("c", prompts.current.value?.secret)
        prompts.cancel(); assertNull(prompts.current.value)
    }

    @Test fun afterAllowSkipsAnAlreadyAcknowledgedLineAndAWidgetWithNoHttpSecretAsksNothing() {
        val a = actions(); acks.acknowledge("a", http)
        assertEquals(0, a.afterAllow("W", listOf(line("a", http), line("ha", https), "net.fetch $http")))
        assertNull(prompts.current.value)
    }

    @Test fun theRowsSendUnencryptedAsksAgainAfterACancelAndOnlyForHttp() {
        val a = actions()
        a.askHttp("W", "a", https); assertNull("https is never asked", prompts.current.value)
        a.askHttp("W", "a", http); prompts.cancel(); assertNull(prompts.current.value)
        a.askHttp("W", "a", http); assertEquals("a", prompts.current.value?.secret)
    }

    // ---- inert below level 7 ----

    @Test fun belowLevelSevenNothingIsAskedStoredForgottenOrShown() {
        val a = actions(6)
        assertFalse(a.enabled)
        assertEquals(0, a.afterAllow("W", listOf(line("a", http)))); assertNull(prompts.current.value)
        a.askHttp("W", "a", http); assertNull(prompts.current.value)
        assertEquals(emptyMap<Any, Any>(), a.saveTyped(mapOf(("ha" to https) to marker))); assertFalse(store.has("ha", https))
        assertEquals(SecretEntry.Next.ShowFailed, a.save(a.request("ha", https, "W"), marker)); assertFalse(store.has("ha", https))
        store.put("ha", https, marker); assertFalse(a.forget("ha", https)); assertTrue("not forgotten", store.has("ha", https))
        assertNull(a.cardStatus(listOf(line("zz", https))))
    }

    @Test fun theVersionMovesWhenAValueAnOkOrARejectionChanges() = runBlocking {
        val a = actions(); val v0 = a.version.first()
        a.save(a.request("ha", https, "W"), marker); val v1 = a.version.first(); assertNotEquals(v0, v1)
        store.markRejected("ha", https); val v2 = a.version.first(); assertNotEquals(v1, v2)
        acks.acknowledge("k", http); val v3 = a.version.first(); assertNotEquals(v2, v3)
        a.forget("ha", https); assertNotEquals(v3, a.version.first())
    }

    @Test fun noValueIsEverInAStateOrAPrompt() {
        val a = actions(); a.save(a.request("ha", https, "W"), marker); a.afterAllow("W", listOf(line("ha", http)))
        assertFalse(marker in prompts.current.value.toString()); assertFalse(marker in a.state("ha", https).toString())
    }
}
