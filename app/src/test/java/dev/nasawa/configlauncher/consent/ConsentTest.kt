package dev.nasawa.configlauncher.consent

import dev.nasawa.configlauncher.config.ConfigCodec
import dev.nasawa.configlauncher.config.ParseResult
import dev.nasawa.configlauncher.consent.Consent.State
import dev.nasawa.configlauncher.model.LauncherConfig
import dev.nasawa.configlauncher.store.ConfigEngine
import dev.nasawa.configlauncher.store.LastGoodStore
import dev.nasawa.configlauncher.store.LocalFileSource
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** #138 S3-B: approval ceiling, Turn off / Forget approval, Q-D5 source rules, status.json consent map. */
class ConsentTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun doc(vararg cards: String) =
        """{"schemaVersion":1,"grid":{"columns":4,"rows":6},"pages":[{"id":"home","items":[]}],"elements":[${cards.joinToString(",")}]}"""
    private fun card(id: String = "w-1", caps: String = """{"kind":"data.file"}""", extra: String = "", y: Int = 0, requires: Int = 4) =
        """{"id":"$id","type":"card","requires":$requires,"page":"home","x":0,"y":$y,"w":2,"h":2,"title":"Example Co",$extra"capabilities":[$caps],"layouts":{"2x2":[{"type":"text","text":"hi"}]}}"""
    private fun cfg(s: String): LauncherConfig = (ConfigCodec.decode(s) as? ParseResult.Ok)?.config ?: error("invalid: ${(ConfigCodec.decode(s) as ParseResult.Invalid).errors}")
    private fun store() = ConsentStore(tmp.newFolder())
    private fun ConsentStore.state(c: LauncherConfig, id: String = "w-1") = report(c).single { it.id == id }.state

    private val open = """{"kind":"ui.openUrl"}"""
    private val src = """"source":"status.example.com","""

    @Test fun linesAreTheFingerprint() {
        val c = cfg(doc(card(caps = """$open,{"kind":"ui.openApp","packages":["org.b","org.a"]},{"kind":"ui.reload"},{"kind":"data.file"}""", extra = src)))
        assertEquals(listOf("data.file", "ui.openApp org.a", "ui.openApp org.b", "ui.openUrl https://status.example.com", "ui.reload"),
            Consent.lines(c.elements!![0]))
        // Bare ui.openUrl without source adds no line; http:// is kept, so it never matches the https form.
        assertEquals(emptyList<String>(), Consent.lines(cfg(doc(card(caps = open))).elements!![0]))
        assertEquals(listOf("ui.openUrl http://nas.example"), Consent.lines(cfg(doc(card(caps = open, extra = """"source":"http://nas.example","""))).elements!![0]))
    }

    @Test fun silentKindsGoLiveWithNoPrompt() {
        val s = store()
        val c = cfg(doc(card(caps = """{"kind":"data.file"},{"kind":"ui.reload"},{"kind":"ui.openApp","packages":["org.a"]}""")))
        assertEquals(State.Allowed, s.state(c))
        // Q-D5 follow-up: bare ui.openUrl without source needs no Allow either (every tap confirms).
        assertEquals(State.Allowed, s.state(cfg(doc(card(caps = open)))))
    }

    @Test fun sourceNeedsOkAndOnlyANewOrChangedSourceReprompts() {
        val s = store()
        val v1 = cfg(doc(card(caps = """{"kind":"data.file"},$open""", extra = src)))
        s.settle(v1)
        val st = s.report(v1).single()
        assertEquals(State.NeedsApproval, st.state)
        assertEquals(listOf("ui.openUrl https://status.example.com"), st.missing)
        assertEquals("elements[0]: widget \"Example Co\" is waiting for approval on this phone. It isn't shown until then.", st.warning)
        s.allow("w-1", st.lines, v1)
        assertEquals(State.Allowed, s.state(v1))
        // Removing source: stricter (every tap confirms), stays live.
        assertEquals(State.Allowed, s.state(cfg(doc(card(caps = """{"kind":"data.file"},$open""")))))
        // Changed host, or https -> http (no silent downgrade): needs OK again; only the new line is missing.
        for (other in listOf("example.com", "http://status.example.com")) {
            val v2 = cfg(doc(card(caps = """{"kind":"data.file"},$open""", extra = """"source":"$other",""")))
            val r = s.report(v2).single()
            assertEquals(other, State.NeedsApprovalAgain, r.state)
            assertEquals(1, r.missing.size)
            assertEquals("elements[0]: widget \"Example Co\" asks for more access and is waiting for approval on this phone. It isn't shown until then.", r.warning)
        }
        // Bare and https:// spellings of the same source are one line.
        assertEquals(State.Allowed, s.state(cfg(doc(card(caps = """{"kind":"data.file"},$open""", extra = """"source":"https://status.example.com",""")))))
    }

    @Test fun ceilingIsAUnionThatNeverShrinks() {
        val s = store()
        val a = cfg(doc(card(caps = open, extra = """"source":"a.org",""")))
        s.allow("w-1", s.report(a).single().lines, a)
        val b = cfg(doc(card(caps = open, extra = """"source":"b.org",""")))
        s.allow("w-1", s.report(b).single().lines, b)
        // Back to a.org (an earlier version): live with no prompt.
        s.settle(a)
        assertEquals(State.Allowed, s.state(a))
        assertEquals(setOf("ui.openUrl https://a.org", "ui.openUrl https://b.org"), s.entry("w-1")!!.ceiling)
    }

    @Test fun broadeningASilentlyLiveCardReadsAgain() {
        val s = store()
        s.settle(cfg(doc(card())))
        assertEquals(setOf("data.file"), s.entry("w-1")!!.ceiling)
        assertEquals(State.NeedsApprovalAgain, s.state(cfg(doc(card(caps = """{"kind":"data.file"},$open""", extra = src)))))
    }

    @Test fun turnOffKeepsTheCeilingAndForgetClearsIt() {
        val s = store()
        val c = cfg(doc(card(caps = open, extra = src)))
        s.allow("w-1", s.report(c).single().lines, c)
        s.turnOff("w-1")
        val off = s.report(c).single()
        assertEquals(State.Off, off.state)
        assertEquals("elements[0]: widget \"Example Co\" is turned off on this phone.", off.warning)
        assertTrue(off.missing.isEmpty()) // Allow restores with no prompt
        s.turnOn("w-1")
        assertEquals(State.Allowed, s.state(c))

        s.alwaysAllow("w-1", "https://example.com")
        s.forget("w-1")
        val f = s.report(c).single()
        assertEquals(State.Off, f.state) // stays off
        assertEquals(listOf("ui.openUrl https://status.example.com"), f.missing) // next Allow is a fresh full prompt
        assertFalse(s.isAlwaysAllowed("w-1", "https://example.com"))
        assertTrue(s.entry("w-1")!!.ceiling.isEmpty())
        // A silently-live card stays off after Forget too (the switch is sticky).
        s.settle(cfg(doc(card())))
        assertEquals(State.Off, s.state(cfg(doc(card()))))
    }

    @Test fun approvalsPersistAndAreGcdWhenTheElementLeaves() {
        val dir = tmp.newFolder()
        val s = ConsentStore(dir)
        val c = cfg(doc(card(caps = open, extra = src), card(id = "w-2", caps = open, extra = src, y = 2)))
        s.allow("w-1", s.report(c)[0].lines, c); s.allow("w-2", s.report(c)[1].lines, c); s.alwaysAllow("w-2", "https://x.org")
        val again = ConsentStore(dir)
        assertEquals(State.Allowed, again.state(c, "w-2"))
        assertTrue(again.isAlwaysAllowed("w-2", "https://x.org"))
        // w-2 skipped for now (newer requires): its approval is kept. Gone from the file: dropped.
        again.settle(cfg(doc(card(caps = open, extra = src), card(id = "w-2", caps = open, extra = src, y = 2, requires = 9))))
        assertNotNull(again.entry("w-2"))
        again.settle(cfg(doc(card(caps = open, extra = src))))
        assertNull(again.entry("w-2"))
        assertNull(ConsentStore(dir).entry("w-2"))
        // An id change is a new widget.
        assertEquals(State.NeedsApproval, again.state(cfg(doc(card(id = "w-3", caps = open, extra = src))), "w-3"))
    }

    @Test fun heldApprovalSurvivesTheRemoveAndComesBackOnlyThroughUndo() {
        val s = store()
        val c = cfg(doc(card(caps = open, extra = src)))
        s.allow("w-1", s.report(c)[0].lines, c); s.alwaysAllow("w-1", "https://x.org")
        val before = s.entry("w-1")!!
        // #303: held before the Remove write; that write's settle sets it aside instead of GC.
        assertTrue(s.hold("w-1")); assertFalse(s.hold("w-none"))
        s.settle(cfg(doc()))
        assertNull(s.entry("w-1")); assertTrue(s.isAside("w-1"))
        // #502 (row 166): the agent re-adds the same card meanwhile: same id, provider, profile and scope, so it gets the approval back.
        s.settle(c)
        assertEquals(State.Allowed, s.state(c))
        assertFalse(s.isAside("w-1"))
        // The agent removes theirs again: an ordinary GC, the approval is gone with the card.
        s.settle(cfg(doc()))
        assertNull(s.entry("w-1"))
        // Undo of the first removal finds nothing held any more (the handover ended that hold): the card starts from scratch.
        s.restore("w-1")
        s.settle(c)
        assertEquals(State.NeedsApproval, s.state(c))
        // Approve it again, as the user would.
        s.allow("w-1", s.report(c)[0].lines, c); s.alwaysAllow("w-1", "https://x.org")
        assertEquals(before.ceiling, s.entry("w-1")!!.ceiling)
        // A second remove whose window ends: released (the normal GC).
        s.hold("w-1"); s.settle(cfg(doc())); s.release("w-1")
        assertFalse(s.isAside("w-1"))
        s.restore("w-1")
        assertNull(s.entry("w-1"))
    }

    @Test fun anUndoWhoseWriteFailedSetsTheApprovalAsideAgain() {
        // #314 GO follow-up: restore ran before the Undo write; the write failed and the agent re-added w-1 before the
        // Retry. setAside puts the record back aside, so the agent's card asks from scratch.
        val s = store()
        val c = cfg(doc(card(caps = open, extra = src)))
        s.allow("w-1", s.report(c)[0].lines, c); s.alwaysAllow("w-1", "https://x.org")
        s.hold("w-1"); s.settle(cfg(doc()))
        s.restore("w-1")
        assertFalse(s.isAside("w-1"))
        s.setAside("w-1")                              // the Undo write failed: no settle ran
        assertTrue(s.isAside("w-1")); assertNull(s.entry("w-1"))
        s.settle(c)                                    // the Retry's merge kept the agent's card, not the Restore
        // #502 (row 166): the agent's card is the same card, so it gets the held approval back.
        assertEquals(State.Allowed, s.state(c))
        assertTrue(s.isAlwaysAllowed("w-1", "https://x.org"))
        s.setAside("w-none"); s.release("w-1")
        assertEquals("not taken from the re-added card", State.Allowed, s.state(c))
    }

    @Test fun heldApprovalGoesBackToTheSameCardTheAgentReAddsAndStaysThroughRelease() {
        // #502 (Archimedes, row 166): the same card re-added during the window inherits the held approval.
        val s = store()
        val c = cfg(doc(card(caps = open, extra = src)))
        s.allow("w-1", s.report(c)[0].lines, c); s.alwaysAllow("w-1", "https://x.org")
        s.hold("w-1"); s.settle(cfg(doc()))
        s.settle(c)                                   // the agent re-adds w-1 during the window
        assertEquals(State.Allowed, s.state(c))
        assertTrue(s.isAlwaysAllowed("w-1", "https://x.org"))
        assertFalse(s.isAside("w-1"))
        s.settle(c)
        assertEquals(State.Allowed, s.state(c))
        s.release("w-1")                              // the window ends: the approval is not taken from the card
        assertEquals(State.Allowed, s.state(c))
        assertTrue(s.isAlwaysAllowed("w-1", "https://x.org"))
    }

    private fun netCard(origins: String, secrets: String = "[]") =
        """{"id":"w-1","type":"card","requires":7,"page":"home","x":0,"y":0,"w":2,"h":2,"title":"Example Co","capabilities":[{"kind":"data.file"},{"kind":"net.fetch","origins":ORIGINS,"secrets":SECRETS}],"layouts":{"2x2":[{"type":"text","text":"hi"}]}}"""
            .replace("ORIGINS", origins).replace("SECRETS", secrets)
    private fun appWidgetEl(profile: String? = null) =
        """{"id":"w-1","type":"appWidget","requires":5,"page":"home","x":0,"y":0,"w":2,"h":2,"content":{"provider":{"package":"com.example","class":".W"}PROFILE}}"""
            .replace("PROFILE", if (profile != null) ""","profile":"PROFILE2"""".replace("PROFILE2", profile) else "")

    /** Remove the approved [before] element, then the agent re-adds [after] with the same id. */
    private fun reAdd(before: String, after: String): Pair<ConsentStore, LauncherConfig> {
        val s = store()
        val c = cfg(doc(before))
        s.settle(c)
        if (s.report(c).isNotEmpty()) s.allow("w-1", s.report(c)[0].lines, c)
        s.hold("w-1"); s.settle(cfg(doc()))
        val a = cfg(doc(after))
        s.settle(a)
        return s to a
    }

    @Test fun scopeUnchangedNetCardInheritsTheApproval() {
        val card = netCard("""["https://ha.example.com","https://api.example.com"]""", """["ha"]""")
        val (s, a) = reAdd(card, card)
        assertEquals(State.Allowed, s.state(a)); assertFalse(s.isAside("w-1"))
    }

    private fun assertFresh(before: String, after: String) {
        val (s, a) = reAdd(before, after)
        assertTrue("stays aside", s.isAside("w-1"))
        assertTrue("fresh consent: no approval carried over", s.entry("w-1")?.ceiling.orEmpty().isEmpty())
        s.release("w-1")
        assertTrue(s.entry("w-1")?.ceiling.orEmpty().isEmpty())
    }

    @Test fun anAddedOriginGetsAFreshConsentTile() = assertFresh(
        netCard("""["https://ha.example.com"]"""), netCard("""["https://ha.example.com","https://api.example.com"]"""))

    @Test fun aRemovedOriginGetsAFreshConsentTile() = assertFresh(
        netCard("""["https://ha.example.com","https://api.example.com"]"""), netCard("""["https://ha.example.com"]"""))

    @Test fun anAddedEntityGetsAFreshConsentTile() = assertFresh(
        netCard("""["https://ha.example.com"]"""), netCard("""["https://ha.example.com"]""", """["ha"]"""))

    @Test fun aRemovedEntityGetsAFreshConsentTile() = assertFresh(
        netCard("""["https://ha.example.com"]""", """["ha"]"""), netCard("""["https://ha.example.com"]"""))

    @Test fun aChangedOpenUrlOriginGetsAFreshConsentTile() = assertFresh(
        card(caps = open, extra = src), card(caps = open, extra = """"source":"other.example.com","""))

    @Test fun aReAddedElementOfAnotherTypeGetsAFreshConsentTile() {
        // A card has no provider; an appWidget with the same id is another type and provider.
        val (s, _) = reAdd(card(caps = open, extra = src), appWidgetEl())
        assertTrue(s.isAside("w-1")); assertNull(s.entry("w-1"))
    }

    @Test fun aSkippedReAddedCardDoesNotInherit() {
        val (s, _) = reAdd(card(caps = open, extra = src), card(caps = open, extra = src, requires = 9))
        assertTrue(s.isAside("w-1"))
    }

    @Test fun aFirstWindowsReleaseDoesNotFreeASecondRemovalsHeldApproval() {
        // remove -> the agent re-adds the same card (inherits) -> remove again while the first window is open -> the first window ends.
        val s = store()
        val c = cfg(doc(card(caps = open, extra = src)))
        s.settle(c); s.allow("w-1", s.report(c)[0].lines, c)
        assertTrue(s.hold("w-1")); val first = s.holdToken("w-1")
        s.settle(cfg(doc()))
        s.settle(c)
        assertEquals(State.Allowed, s.state(c))
        assertTrue(s.hold("w-1")); val second = s.holdToken("w-1")
        assertTrue(first != second)
        s.settle(cfg(doc()))
        assertTrue(s.isAside("w-1"))
        s.release("w-1", first)
        assertTrue("the second removal's approval is still held", s.isAside("w-1"))
        s.restore("w-1"); s.settle(c)
        assertEquals(State.Allowed, s.state(c))
        // Removed again; the second-type window ends without Undo: freed once, and an older token frees nothing.
        s.hold("w-1"); val third = s.holdToken("w-1")
        s.settle(cfg(doc()))
        s.release("w-1", second)
        assertTrue("an older token frees nothing", s.isAside("w-1"))
        s.release("w-1", third)
        assertFalse(s.isAside("w-1"))
        s.restore("w-1"); assertNull(s.entry("w-1"))
    }

    @Test fun unreadableStoreAsksAgain() {
        val dir = tmp.newFolder()
        File(dir, "consent.json").writeText("{nope")
        assertEquals(State.NeedsApproval, ConsentStore(dir).state(cfg(doc(card(caps = open, extra = src)))))
    }

    @Test fun skippedCardsHaveNoConsentState() {
        val c = cfg(doc(card(caps = open, extra = src, requires = 9)))
        assertTrue(store().report(c).isEmpty())
    }

    @Test fun statusJsonHasTheConsentMapButNeverTheApprovals() = runBlocking {
        val dir = tmp.newFolder("src")
        val src0 = LocalFileSource(dir)
        src0.file.writeText(doc(card(caps = open, extra = src), card(id = "w-2", y = 2)))
        val store = ConsentStore(tmp.newFolder("consent"))
        val e = ConfigEngine(src0, LastGoodStore(tmp.newFolder()), 0, consent = store)
        e.poll(force = true)
        fun status() = Json.parseToJsonElement(File(dir, ".configlauncher/status.json").readText()).jsonObject
        val s = status()
        assertEquals("ok", s["result"]!!.jsonPrimitive.content)
        val m = s["consent"]!!.jsonObject
        assertEquals("needsApproval", m["w-1"]!!.jsonObject["state"]!!.jsonPrimitive.content)
        assertEquals("allowed", m["w-2"]!!.jsonObject["state"]!!.jsonPrimitive.content)
        assertNull(m["w-2"]!!.jsonObject["warning"])
        val w = "elements[0]: widget \"Example Co\" is waiting for approval on this phone. It isn't shown until then."
        assertEquals(w, m["w-1"]!!.jsonObject["warning"]!!.jsonPrimitive.content)
        assertTrue(s["warnings"]!!.jsonArray.map { it.jsonPrimitive.content }.contains(w))
        assertFalse(File(dir, ".configlauncher/status.json").readText().contains("ceiling"))
        assertFalse(dir.walk().any { it.name == "consent.json" })

        // The engine checks against the file it has loaded: lines the card doesn't declare are refused.
        assertFalse(e.allowConsent("w-1", listOf("ui.openUrl https://evil.example")))
        assertFalse(e.allowConsent("w-gone", e.consentReport().single { it.id == "w-1" }.lines))
        assertTrue(e.allowConsent("w-1", e.consentReport().single { it.id == "w-1" }.lines))
        e.consentChanged()
        assertEquals("allowed", status()["consent"]!!.jsonObject["w-1"]!!.jsonObject["state"]!!.jsonPrimitive.content)
        store.turnOff("w-1"); e.consentChanged()
        assertEquals("off", status()["consent"]!!.jsonObject["w-1"]!!.jsonObject["state"]!!.jsonPrimitive.content)
    }

    private fun openAppCard(pkgs: String) = card(caps = """{"kind":"ui.openApp","packages":PACKS}""".replace("PACKS", pkgs))

    @Test fun aChangedOpenAppPackageGetsAFreshConsentTile() {
        // Grace #502 nit (a): the entities half that is the ui.openApp packages.
        for ((before, after) in listOf("""["org.a"]""" to """["org.a","org.b"]""", """["org.a","org.b"]""" to """["org.a"]""", """["org.a"]""" to """["org.b"]""")) {
            val (s, a) = reAdd(openAppCard(before), openAppCard(after))
            assertTrue("$before -> $after stays aside", s.isAside("w-1"))
        }
        val (s, a) = reAdd(openAppCard("""["org.a","org.b"]"""), openAppCard("""["org.b","org.a"]"""))
        assertFalse("same packages, any order: inherited", s.isAside("w-1"))
    }

    @Test fun aBroadenedFileThenTheCardReAddedKeepsTheOldCeilingAndAsksAgain() {
        // Grace #502 nit (b)
        val s = store()
        val a = cfg(doc(netCard("""["https://ha.example.com"]""")))
        s.settle(a); s.allow("w-1", s.report(a)[0].lines, a)
        val ceiling = s.entry("w-1")!!.ceiling
        val ab = cfg(doc(netCard("""["https://ha.example.com","https://api.example.com"]""")))
        s.settle(ab)
        assertEquals(State.NeedsApprovalAgain, s.state(ab))
        s.hold("w-1"); s.settle(cfg(doc()))
        s.settle(ab)
        assertEquals(State.NeedsApprovalAgain, s.state(ab))
        assertEquals(ceiling, s.entry("w-1")!!.ceiling)
    }

    @Test fun theNoSettleFallbackComparesTheApprovalsOwnLines() {
        // Grace #502 nit (c): approved before any settle saw the card, so the identity comes from the approval's own lines.
        fun run(after: String): ConsentStore {
            val s = store()
            val c = cfg(doc(netCard("""["https://ha.example.com"]""", """["ha"]""")))
            s.allow("w-1", Consent.lines(c.elements!![0], 7), c)
            s.hold("w-1"); s.settle(cfg(doc()))
            assertTrue(s.isAside("w-1"))
            s.settle(cfg(doc(after)))
            return s
        }
        assertFalse("same scope inherits", run(netCard("""["https://ha.example.com"]""", """["ha"]""")).isAside("w-1"))
        assertTrue("added origin: fresh", run(netCard("""["https://ha.example.com","https://api.example.com"]""", """["ha"]""")).isAside("w-1"))
        assertTrue("removed entity: fresh", run(netCard("""["https://ha.example.com"]""")).isAside("w-1"))
    }
}
