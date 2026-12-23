package dev.nasawa.configlauncher.consent

import dev.nasawa.configlauncher.config.ConfigCodec
import dev.nasawa.configlauncher.config.Elements
import dev.nasawa.configlauncher.config.ParseResult
import dev.nasawa.configlauncher.consent.Consent.State
import dev.nasawa.configlauncher.model.LauncherConfig
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * RW-10 (#409; reflow-widgets.md §6.1, §6.5; ux.md §17.6, §17.13): the ceiling lines `net.fetch <origin>` and `secret <name> @ <origin>`, both needing the OK, and `approvedOrigins`.
 * Tests build at level 7 and never read the real clock.
 */
class ConsentRw10Test {
    @get:Rule val tmp = TemporaryFolder()
    private val A = "https://ha.example.com:443"
    private val B = "https://api.example.com:443"
    private val H = "http://192.168.1.5:80"

    private fun doc(vararg els: String) =
        """{"schemaVersion":1,"grid":{"columns":4,"rows":6},"pages":[{"id":"home","items":[]}],"elements":[${els.joinToString(",")}]}"""
    private fun card(id: String = "w-1", origins: String = """["https://ha.example.com","https://api.example.com"]""", secrets: String = """["ha"]""", y: Int = 0, sources: String = "") =
        """{"id":"$id","type":"card","requires":7,"page":"home","x":0,"y":$y,"w":2,"h":2,"title":"Example Co",$sources"capabilities":[{"kind":"data.file"},{"kind":"net.fetch","origins":$origins,"secrets":$secrets}],"layouts":{"2x2":[{"type":"text","text":"hi"}]}}"""
    private fun cfg(s: String): LauncherConfig = (ConfigCodec.decode(s, featureLevel = Elements.FL_FETCH) as? ParseResult.Ok)?.config
        ?: error("invalid: ${(ConfigCodec.decode(s, featureLevel = Elements.FL_FETCH) as ParseResult.Invalid).errors}")
    private fun store(level: Int = 7, now: Long = 42L) = ConsentStore(tmp.newFolder(), clock = { now }, featureLevel = level)

    @Test fun theLinesAreOneNetLinePerOriginAndTheCrossProductOfSecretsAndOriginsFromTheCapabilitiesOnly() {
        // The one source reads only ha: the lines still come from the capabilities, so api is in too (§6.1).
        val c = cfg(doc(card(sources = """"data":{"sources":[{"name":"x","url":"https://ha.example.com/y"}]},""")))
        assertEquals(listOf("data.file", "net.fetch https://api.example.com:443", "net.fetch https://ha.example.com:443",
            "secret ha @ https://api.example.com:443", "secret ha @ https://ha.example.com:443"), Consent.lines(c.elements!![0], 7))
        val two = cfg(doc(card(secrets = """["ha","k"]""", origins = """["https://ha.example.com"]""")))
        assertEquals(listOf("secret ha @ $A", "secret k @ $A"), Consent.lines(two.elements!![0], 7).filter { it.startsWith("secret ") })
    }

    @Test fun belowLevelSevenTheLineIsTheBareKindAsBefore() {
        val c = cfg(doc(card()))
        assertEquals(listOf("data.file", "net.fetch"), Consent.lines(c.elements!![0], 6))
    }

    @Test fun netAndSecretLinesNeedTheUsersOkAndOtherSilentKindsStillDont() {
        assertTrue(Consent.needsOk("net.fetch $A")); assertTrue(Consent.needsOk("secret ha @ $A")); assertTrue(Consent.needsOk("ui.openUrl https://x.example"))
        assertFalse(Consent.needsOk("data.file")); assertFalse(Consent.needsOk("ui.reload")); assertFalse(Consent.needsOk("ui.openApp org.a"))
    }

    @Test fun aFetchCardWaitsForTheOkThenGoesLive() {
        val s = store(); val c = cfg(doc(card()))
        val st = s.report(c).single()
        assertEquals(State.NeedsApproval, st.state)
        assertEquals(listOf("net.fetch $B", "net.fetch $A", "secret ha @ $B", "secret ha @ $A").sorted(), st.missing.sorted())
        assertTrue("data.file needs no OK", "data.file" !in st.missing)
        assertTrue(s.allow("w-1", st.lines, c))
        assertEquals(State.Allowed, s.report(c).single().state)
    }

    @Test fun aNewOriginOrANewSecretNameIsABroadeningAndOnlyTheNewLinesAreMissing() {
        val s = store(); val v1 = cfg(doc(card(origins = """["https://ha.example.com"]""")))
        s.allow("w-1", s.report(v1).single().lines, v1)
        val v2 = cfg(doc(card(origins = """["https://ha.example.com","https://api.example.com"]""")))
        val st = s.report(v2).single()
        assertEquals(State.NeedsApprovalAgain, st.state)
        assertEquals(listOf("net.fetch $B", "secret ha @ $B"), st.missing.sorted())
        val v3 = cfg(doc(card(origins = """["https://ha.example.com"]""", secrets = """["ha","extra"]""")))
        assertEquals(listOf("secret extra @ $A"), s.report(v3).single().missing)
        // Fewer lines never asks again (the ceiling never shrinks).
        assertEquals(State.Allowed, s.report(cfg(doc(card(origins = """["https://ha.example.com"]""", secrets = "[]")))).single().state)
    }

    // ---- approvedOrigins: exactly what the user approved ----

    @Test fun approvedOriginsAreTheNetFetchOriginsOfTheCeilingAndNothingBeforeTheOk() {
        val s = store(); val c = cfg(doc(card()))
        assertEquals(emptySet<String>(), s.approvedOrigins("w-1"))
        assertEquals(emptySet<String>(), s.approvedOrigins("nobody"))
        s.settle(c); assertEquals("a card that merely declares an origin has not approved it", emptySet<String>(), s.approvedOrigins("w-1"))
        s.allow("w-1", s.report(c).single().lines, c)
        assertEquals(setOf(A, B), s.approvedOrigins("w-1"))
    }

    @Test fun anApprovalOfOneOriginIsNotAnApprovalOfTheOther() {
        val s = store(); val v1 = cfg(doc(card(origins = """["https://ha.example.com"]""")))
        s.allow("w-1", s.report(v1).single().lines, v1)
        assertEquals(setOf(A), s.approvedOrigins("w-1"))
        // The file now also declares B: until it is allowed, it is not approved.
        s.settle(cfg(doc(card()))); assertEquals(setOf(A), s.approvedOrigins("w-1"))
    }

    @Test fun httpAndHttpsOfOneHostAreSeparateApprovals() {
        val s = store(); val https = cfg(doc(card(origins = """["https://nas.example"]""", secrets = "[]")))
        s.allow("w-1", s.report(https).single().lines, https)
        val both = cfg(doc(card(origins = """["https://nas.example","http://nas.example"]""", secrets = "[]")))
        val st = s.report(both).single()
        assertEquals(State.NeedsApprovalAgain, st.state); assertEquals(listOf("net.fetch http://nas.example:80"), st.missing)
        assertEquals(setOf("https://nas.example:443"), s.approvedOrigins("w-1"))
        assertFalse("a sheet that showed only the https line can't approve the http one", s.allow("w-1", listOf("data.file", "net.fetch https://nas.example:443"), both))
        assertEquals(setOf("https://nas.example:443"), s.approvedOrigins("w-1"))
        assertTrue(s.allow("w-1", st.lines, both))
        assertEquals(setOf("https://nas.example:443", "http://nas.example:80"), s.approvedOrigins("w-1"))
    }

    @Test fun approvalsAreKeptPerWidgetAndForgetApprovalLeavesNothing() {
        val s = store(); val c = cfg(doc(card(), card(id = "w-2", y = 2, origins = """["https://other.example"]""", secrets = "[]")))
        s.allow("w-1", s.report(c).single { it.id == "w-1" }.lines, c); s.allow("w-2", s.report(c).single { it.id == "w-2" }.lines, c)
        assertEquals(setOf(A, B), s.approvedOrigins("w-1")); assertEquals(setOf("https://other.example:443"), s.approvedOrigins("w-2"))
        s.turnOff("w-1"); assertEquals("Turn off keeps the approval (it is off, not forgotten)", setOf(A, B), s.approvedOrigins("w-1"))
        s.forget("w-1"); assertEquals(emptySet<String>(), s.approvedOrigins("w-1")); assertEquals(setOf("https://other.example:443"), s.approvedOrigins("w-2"))
    }

    @Test fun anApprovedOriginTheFileNoLongerDeclaresStaysApprovedBecauseTheCeilingNeverShrinks() {
        val s = store(); val v1 = cfg(doc(card()))
        s.allow("w-1", s.report(v1).single().lines, v1)
        s.settle(cfg(doc(card(origins = """["https://ha.example.com"]"""))))
        assertEquals(setOf(A, B), s.approvedOrigins("w-1"))
    }

    @Test fun belowLevelSevenNothingIsApprovedToFetchAndTheCardHasNoConsentState() {
        val dir = tmp.newFolder(); val c = cfg(doc(card()))
        val on = ConsentStore(dir, clock = { 1L }, featureLevel = 7); on.allow("w-1", on.report(c).single().lines, c)
        assertEquals(setOf(A, B), on.approvedOrigins("w-1"))
        val off = ConsentStore(dir, clock = { 1L }, featureLevel = 6)
        assertEquals("the same files read at level 6 approve nothing", emptySet<String>(), off.approvedOrigins("w-1"))
        assertEquals(emptyList<Any>(), off.report(c))
    }

    // ---- the prompt, the review row and the detail page ----

    private fun open(s: ConsentStore, c: LauncherConfig, level: Int = 7) = ConsentUi.open(c, s.report(c), s::entry, "w-1", level)!!

    @Test fun thePromptShowsOneConnectLineAndTheSecretLinesAndOnlyNewOnesWhenBroadened() {
        val s = store(); val c = cfg(doc(card()))
        val o = open(s, c)
        assertFalse(o.prompt.broadened)
        assertEquals(listOf(ConsentUi.Line.Kind.ShowFile, ConsentUi.Line.Kind.Net, ConsentUi.Line.Kind.Secret, ConsentUi.Line.Kind.Secret), ConsentUi.group(o.prompt.lines).map { it.kind })
        assertEquals(listOf(B, A).sorted(), ConsentUi.group(o.prompt.lines).single { it.kind == ConsentUi.Line.Kind.Net }.origins.sorted())
        assertEquals(setOf("ha" to A, "ha" to B), ConsentUi.secretLines(o.prompt.lines).map { it.arg!! to it.origin!! }.toSet())
        // Broadened: the already-allowed line group holds A, the new one only B.
        val v1 = cfg(doc(card(origins = """["https://ha.example.com"]""")))
        s.settle(v1); s.allow("w-1", s.report(v1).single().lines, v1)
        val b = open(s, c).prompt
        assertTrue(b.broadened)
        assertEquals(listOf(B), b.newLines.single { it.kind == ConsentUi.Line.Kind.Net }.origins)
        assertEquals(listOf("ha" to B), ConsentUi.secretLines(b.newLines).map { it.arg!! to it.origin!! })
        assertEquals(listOf(A), b.already.single { it.kind == ConsentUi.Line.Kind.Net }.origins)
    }

    @Test fun theOpenSheetGoesStaleWhenTheCardGainsAnOriginAndAllowRefusesWhatWasntShown() {
        val s = store(); val c = cfg(doc(card(origins = """["https://ha.example.com"]""")))
        val o = open(s, c)
        assertTrue(ConsentUi.current(o, s.report(c)))
        val grown = cfg(doc(card()))
        assertFalse(ConsentUi.current(o, s.report(grown)))
        assertFalse(s.allow("w-1", o.lines, grown)); assertEquals(emptySet<String>(), s.approvedOrigins("w-1"))
        assertTrue(s.allow("w-1", o.lines, c)); assertEquals(State.Allowed, s.report(c).single().state)
    }

    @Test fun aNewNetOrSecretLineCountsAsInternetAndThereIsNoNewNounOrChip() {
        val s = store(); val c = cfg(doc(card()))
        val row = ConsentUi.review(c, s.report(c), s.entries(), 7).needs.single()
        assertEquals(listOf(ConsentUi.Noun.Internet), row.news)
        s.allow("w-1", s.report(c).single().lines, c)
        assertEquals(listOf(ConsentUi.Chip.Show, ConsentUi.Chip.Internet), ConsentUi.review(c, s.report(c), s.entries(), 7).allowed.single().chips)
        assertEquals("no noun or chip beyond the three tiers", setOf("Data", "Apps", "Links", "Internet"), ConsentUi.Noun.values().map { it.name }.toSet())
        assertEquals(setOf("Show", "Open", "Internet"), ConsentUi.Chip.values().map { it.name }.toSet())
    }

    @Test fun thePrivateNoteIsForALiteralLanAddressOrLocalhostOverHttpAndNothingElse() {
        listOf("http://192.168.1.5:80", "http://10.0.0.2:8123", "http://172.16.0.9:80", "http://169.254.1.1:80").forEach { assertTrue(it, ConsentUi.privateNote(it)) }
        // #535 item 2: loopback is this phone itself, not "your local network".
        listOf("http://localhost:80", "http://localhost:8123", "http://127.0.0.1:8765", "http://127.0.0.2:80", "http://[::1]:8765").forEach { assertFalse(it, ConsentUi.privateNote(it)); assertTrue(it, ConsentUi.loopbackOrigin(it)) }
        listOf("http://192.168.1.5:80", "http://nas.local:80", "https://localhost:443", "https://127.0.0.1:443", "http://[64:ff9b::7f00:1]:80").forEach { assertFalse(it, ConsentUi.loopbackOrigin(it)) }
        assertTrue("NAT64 keeps its LAN note", ConsentUi.privateNote("http://[64:ff9b::7f00:1]:80"))
        assertTrue(ConsentUi.loopbackOrigin("http://[::ffff:127.0.0.1]:80"))
        listOf("http://nas.local:80", "http://ha.lan:80", "http://nas.example.com:80", "https://192.168.1.5:443", "https://localhost:443", "https://ha.example.com:443", "http://8.8.8.8:80", "http://93.184.216.34:80").forEach { assertFalse(it, ConsentUi.privateNote(it)) }
    }

    @Test fun theDetailPageKnowsEverySecretLineDeclaredOrOnlyApprovedAndMarksTheUnusedOne() {
        val s = store(); val v1 = cfg(doc(card(secrets = """["ha","old"]""", origins = """["https://ha.example.com"]""")))
        s.allow("w-1", s.report(v1).single().lines, v1)
        val now = cfg(doc(card(secrets = """["ha"]""", origins = """["https://ha.example.com"]""")))
        val d = ConsentUi.detail(now, s.report(now).single(), s.entry("w-1"), { n, _ -> if (n == "ha") SecretStates.State.Rejected else SecretStates.State.Saved }, 7)!!
        assertEquals(mapOf(("ha" to A) to SecretStates.State.Rejected, ("old" to A) to SecretStates.State.Saved), d.secrets)
        assertEquals("only ha is declared now", listOf("ha"), d.lines.map { it.first }.filter { it.kind == ConsentUi.Line.Kind.Secret }.map { it.arg })
        val unused = d.approved.filter { it.first.kind == ConsentUi.Line.Kind.Secret && it.second }.map { it.first.arg }
        assertEquals("Not used now", listOf("old"), unused)
    }

    @Test fun enteringOrForgettingAValueWritesNoHistoryAndAddingALineUsesTheExistingRows() {
        val s = store(); val v1 = cfg(doc(card(origins = """["https://ha.example.com"]""")))
        s.settle(v1); s.allow("w-1", s.report(v1).single().lines, v1)
        val before = s.entry("w-1")!!.history
        val v2 = cfg(doc(card(origins = """["https://ha.example.com"]""", secrets = "[]")))
        s.settle(v2)
        val h = s.entry("w-1")!!.history.drop(before.size)
        assertTrue("a removed line is the existing No-longer-asks row", h.isNotEmpty() && h.all { it.kind == Consent.Event.Kind.NoLonger })
        assertEquals(listOf("secret ha @ $A"), h.mapNotNull { it.arg })
        assertEquals(Consent.Event.Kind.values().map { it.name }.toSet(), setOf("Allowed", "TurnedOff", "TurnedOn", "Forgotten", "Always", "SiteRemoved", "NoLonger", "Layout"))
    }
}
