package dev.nasawa.configlauncher.fetch

import dev.nasawa.configlauncher.config.ConfigCodec
import dev.nasawa.configlauncher.config.Elements
import dev.nasawa.configlauncher.config.ParseResult
import dev.nasawa.configlauncher.model.LauncherConfig
import dev.nasawa.configlauncher.secrets.SecretValue
import org.junit.Assert.*
import org.junit.Test

/** #369 RW-9: the sources the scheduler runs come straight from the loaded file, with the file's own indexes in the warning paths. */
class SourcePlanTest {
    private fun cfg(vararg cards: String): LauncherConfig {
        val s = """{"schemaVersion":1,"grid":{"columns":4,"rows":12},"pages":[{"id":"home","items":[]},{"id":"two","items":[]}],"elements":[${cards.joinToString(",")}]}"""
        return (ConfigCodec.decode(s, featureLevel = Elements.FL_FETCH) as? ParseResult.Ok)?.config ?: error("invalid: ${(ConfigCodec.decode(s, featureLevel = Elements.FL_FETCH) as ParseResult.Invalid).errors}")
    }
    private fun card(id: String, page: String, sources: String, y: Int = 0, title: String? = null, origins: String = """["https://ha.example.com","https://api.example.com"]""") =
        """{"id":"$id","type":"card","requires":7,${title?.let { """"title":"$it",""" } ?: ""}"page":"$page","x":0,"y":$y,"w":4,"h":3,"capabilities":[{"kind":"data.file"},{"kind":"net.fetch","origins":$origins,"secrets":["ha"]}],"data":{"sources":$sources},"layouts":{"1x1":[{"type":"text","text":"hi"}]}}"""

    private fun o(u: String) = dev.nasawa.configlauncher.config.Origins.ofUrl(u)!!
    /** What the user approved for every card here (RW-10): both of the card's declared origins. */
    private val both: (String) -> Set<String> = { setOf(o("https://ha.example.com"), o("https://api.example.com")) }

    @Test fun everySourceBecomesOneSourceWithItsOriginEveryAuthAndTheFilesIndexes() {
        val c = cfg(
            card("a", "home", """[{"name":"one","url":"https://ha.example.com/x","every":"PT5M","auth":[{"secret":"ha","as":"bearer"}],"headers":{"X-A":"b"}},
              {"name":"two","url":"https://api.example.com/y"}]""", title = "Usage"),
            card("b", "two", y = 0, sources = """[{"name":"three","url":"https://ha.example.com/z","every":"PT30S"}]"""),
        )
        val s = SourcePlan.sources(c, 7, both)
        assertEquals(listOf("one", "two", "three"), s.map { it.name })
        assertEquals(listOf("home", "home", "two"), s.map { it.page })
        assertEquals(listOf(5 * 60_000L, RefreshScheduler.DEFAULT_EVERY_MS, 30_000L), s.map { it.everyMs })
        assertEquals(listOf("elements[0].data.sources[0]", "elements[0].data.sources[1]", "elements[1].data.sources[0]"), s.map { it.sourcePath })
        assertEquals(dev.nasawa.configlauncher.config.Origins.ofUrl("https://ha.example.com"), s[0].origin)
        assertEquals(setOf("https://ha.example.com", "https://api.example.com").map { dev.nasawa.configlauncher.config.Origins.ofUrl(it) }.toSet(), s[0].request.approvedOrigins)
        assertEquals("Usage", s[0].request.widget); assertEquals("b", s[2].request.widget)
        assertEquals(listOf(dev.nasawa.configlauncher.secrets.AuthPlacement.Auth("ha", "bearer")), s[0].request.auth)
        assertEquals(mapOf("X-A" to "b"), s[0].request.headers)
        assertEquals(0, s[0].request.elementIndex); assertEquals(1, s[2].request.elementIndex); assertEquals(1, s[1].request.sourceIndex)
    }

    @Test fun aSourceWithASkipRuleIsNotInThePlanAndTheNextOneKeepsItsFileIndex() {
        val c = cfg(card("a", "home", """[{"name":"one","url":"https://ha.example.com/x","headers":{"X":"{data:a}"}},{"name":"two","url":"https://ha.example.com/y"}]"""))
        val s = SourcePlan.sources(c, 7, both)
        assertEquals(listOf("two"), s.map { it.name }); assertEquals("elements[0].data.sources[1]", s.single().sourcePath)
    }

    @Test fun aCardThePhoneMayNotFetchForIsLeftOut() {
        val c = cfg(card("a", "home", """[{"name":"one","url":"https://ha.example.com/x"}]"""), card("b", "home", """[{"name":"one","url":"https://ha.example.com/x"}]""", y = 4))
        assertEquals(listOf("b"), SourcePlan.sources(c, 7, both) { it == "b" }.map { it.request.elementId })
    }

    @Test fun belowLevelSevenThereAreNoSources() {
        assertEquals(emptyList<Any>(), SourcePlan.sources(cfg(card("a", "home", """[{"name":"one","url":"https://ha.example.com/x"}]""")), 6))
    }

    // ---- RW-10: approvedOrigins is exactly what the user approved ----

    @Test fun approvedOriginsAreTheApprovedSetNotTheOnesTheCardDeclares() {
        val c = cfg(card("a", "home", """[{"name":"one","url":"https://ha.example.com/x"},{"name":"two","url":"https://api.example.com/y"}]"""))
        val s = SourcePlan.sources(c, 7, approved = { setOf(o("https://ha.example.com")) })
        assertEquals("the card declares two origins, the user approved one", setOf(o("https://ha.example.com")), s[0].request.approvedOrigins)
        assertEquals(setOf(o("https://ha.example.com")), s[1].request.approvedOrigins)
    }

    @Test fun nothingApprovedMeansNoOriginAndTheDefaultIsNothingToo() {
        val c = cfg(card("a", "home", """[{"name":"one","url":"https://ha.example.com/x"}]"""))
        assertEquals(emptySet<String>(), SourcePlan.sources(c, 7, approved = { emptySet() }).single().request.approvedOrigins)
        assertEquals("no caller gets an origin by forgetting to say", emptySet<String>(), SourcePlan.sources(c, 7).single().request.approvedOrigins)
    }

    @Test fun eachCardGetsItsOwnApprovedSetAndHttpAndHttpsOfOneHostAreSeparate() {
        val c = cfg(card("a", "home", """[{"name":"one","url":"https://ha.example.com/x"}]"""), card("b", "home", """[{"name":"one","url":"https://ha.example.com/x"}]""", y = 4))
        val s = SourcePlan.sources(c, 7, approved = { id -> if (id == "a") setOf(o("http://ha.example.com")) else setOf(o("https://ha.example.com")) })
        assertEquals(setOf(o("http://ha.example.com")), s[0].request.approvedOrigins)
        assertEquals(setOf(o("https://ha.example.com")), s[1].request.approvedOrigins)
        assertNotEquals(o("http://ha.example.com"), o("https://ha.example.com"))
    }

    // ---- resolved secret fingerprint (compared in memory; never printed) ----

    @Test fun withNoLookupOrNoAuthTheFingerprintIsEmpty() {
        val c = cfg(card("a", "home", """[{"name":"one","url":"https://ha.example.com/x","auth":[{"secret":"ha","as":"bearer"}]}]"""))
        assertTrue(SourcePlan.sources(c, 7, both).single().request.secretFingerprint.isEmpty())
        val plain = cfg(card("a", "home", """[{"name":"one","url":"https://ha.example.com/x"}]"""))
        val got = SourcePlan.sources(plain, 7, both, secrets = { _, _ -> SecretValue("unused") }).single().request.secretFingerprint
        assertTrue("a source with no auth has an empty fingerprint", got.isEmpty())
    }

    @Test fun aChangedSecretValueChangesTheFingerprintAndTheSameValueDoesNot() {
        val c = cfg(card("a", "home", """[{"name":"one","url":"https://ha.example.com/x","auth":[{"secret":"ha","as":"bearer"}]}]"""))
        var current = "one"
        val lookup: (String, String) -> SecretValue? = { _, _ -> SecretValue(current) }
        val first = SourcePlan.sources(c, 7, both, secrets = lookup).single().request.secretFingerprint
        val again = SourcePlan.sources(c, 7, both, secrets = lookup).single().request.secretFingerprint
        assertTrue("the same resolved value hashes the same", java.security.MessageDigest.isEqual(first, again))
        assertFalse("each plan builds a new array", first === again)
        current = "two"
        val changed = SourcePlan.sources(c, 7, both, secrets = lookup).single().request.secretFingerprint
        assertFalse("a different resolved value must not compare equal", java.security.MessageDigest.isEqual(first, changed))
        val req = SourcePlan.sources(c, 7, both, secrets = lookup).single().request
        assertEquals("SourceRequest(a[0])", req.toString())
    }

    // ---- #474 S3: card members inside a widgetStack ----

    private fun stackDoc(vararg elements: String, featureLevel: Int = Elements.FEATURE_LEVEL): LauncherConfig {
        val s = """{"schemaVersion":1,"grid":{"columns":4,"rows":12},"pages":[{"id":"home","items":[]},{"id":"two","items":[]}],"elements":[${elements.joinToString(",")}]}"""
        return (ConfigCodec.decode(s, featureLevel = featureLevel) as? ParseResult.Ok)?.config
            ?: error("invalid: ${(ConfigCodec.decode(s, featureLevel = featureLevel) as ParseResult.Invalid).errors}")
    }

    private fun stackCardMember(id: String, sources: String, requires: Int = 7, title: String? = null) =
        """{"id":"$id","type":"card","requires":$requires,${title?.let { """"title":"$it",""" } ?: ""}"capabilities":[{"kind":"data.file"},{"kind":"net.fetch","origins":["https://ha.example.com"],"secrets":["ha"]}],"data":{"sources":$sources},"layouts":{"4x2":[{"type":"text","text":"hi"}]}}"""

    @Test fun stackCardMembersUseStackPageAndMemberSourcePath() {
        val aw = """{"id":"m-aw","type":"appWidget","content":{"provider":{"package":"com.example.w","class":".W"}}}"""
        val cm = stackCardMember("m-card", """[{"name":"one","url":"https://ha.example.com/x","every":"PT2M"}]""", title = "Stack Card")
        val stack = """{"id":"st","type":"widgetStack","requires":8,"page":"two","x":0,"y":0,"w":4,"h":2,"members":[$aw,$cm]}"""
        val c = stackDoc(stack)
        val s = SourcePlan.sources(c, Elements.FEATURE_LEVEL, approved = { id -> if (id == "m-card") setOf(o("https://ha.example.com")) else emptySet() }, allowed = { it == "m-card" })
        assertEquals(1, s.size)
        assertEquals("one", s[0].name)
        assertEquals("two", s[0].page)
        assertEquals(2 * 60_000L, s[0].everyMs)
        assertEquals("elements[0].members[1].data.sources[0]", s[0].sourcePath)
        assertEquals("m-card", s[0].request.elementId)
        assertEquals("Stack Card", s[0].request.widget)
        assertEquals(setOf(o("https://ha.example.com")), s[0].request.approvedOrigins)
    }

    @Test fun skippedOrDisabledStackAndSkippedMemberAreExcludedFromSourcePlan() {
        val cm = stackCardMember("m-card", """[{"name":"one","url":"https://ha.example.com/x"}]""")
        val futureCm = stackCardMember("m-future", """[{"name":"two","url":"https://ha.example.com/y"}]""", requires = 9)
        val stack = """{"id":"st","type":"widgetStack","requires":8,"page":"home","x":0,"y":0,"w":4,"h":2,"members":[$cm,$futureCm]}"""
        // At FL_FETCH (7), the whole stack is skipped -> no sources.
        assertTrue(SourcePlan.sources(stackDoc(stack, featureLevel = 7), 7, both).isEmpty())
        // At FL_WIDGET_STACK (8), m-card is scheduled and m-future (requires: 9) is skipped.
        assertEquals(listOf("m-card"), SourcePlan.sources(stackDoc(stack), Elements.FEATURE_LEVEL, both).map { it.request.elementId })
        // Disabled stack (enabled: false) -> no sources.
        val disabledStack = """{"id":"st","type":"widgetStack","requires":8,"enabled":false,"page":"home","x":0,"y":0,"w":4,"h":2,"members":[$cm]}"""
        assertTrue(SourcePlan.sources(stackDoc(disabledStack), Elements.FEATURE_LEVEL, both).isEmpty())
    }

    /** Grace #559 N3 (probe r4): declaredHttpsOrigins includes stack members' declared origins, canonical, and leaves http out. */
    @Test fun declaredHttpsOriginsIncludeStackMembersAndLeaveHttpOut() {
        val cfgText = """{"schemaVersion":1,"grid":{"columns":4,"rows":6},"pages":[{"id":"home","items":[]}],"elements":[
          {"id":"stack-1","type":"widgetStack","requires":8,"page":"home","x":0,"y":0,"w":4,"h":2,"members":[
            {"id":"m-1","type":"card","requires":7,"layouts":{"4x2":[{"type":"text","text":"a"}]},
             "capabilities":[{"kind":"net.fetch","origins":["https://Member.Example.com:8443/","http://nas.lan:3001"]}]}]},
          {"id":"w-2","type":"card","requires":7,"page":"home","x":0,"y":3,"w":2,"h":2,"layouts":{"2x2":[{"type":"text","text":"b"}]},
             "capabilities":[{"kind":"net.fetch","origins":["https://top.example.com","http://top.example.com"]}]}]}"""
        val c = (ConfigCodec.decode(cfgText.toByteArray()) as ParseResult.Ok).config
        assertEquals(setOf("https://member.example.com:8443", "https://top.example.com:443"), SourcePlan.declaredHttpsOrigins(c))
    }
}
