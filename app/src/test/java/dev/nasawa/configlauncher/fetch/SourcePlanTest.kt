package dev.nasawa.configlauncher.fetch

import dev.nasawa.configlauncher.config.ConfigCodec
import dev.nasawa.configlauncher.config.Elements
import dev.nasawa.configlauncher.config.ParseResult
import dev.nasawa.configlauncher.model.LauncherConfig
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

    @Test fun everySourceBecomesOneSourceWithItsOriginEveryAuthAndTheFilesIndexes() {
        val c = cfg(
            card("a", "home", """[{"name":"one","url":"https://ha.example.com/x","every":"PT5M","auth":[{"secret":"ha","as":"bearer"}],"headers":{"X-A":"b"}},
              {"name":"two","url":"https://api.example.com/y"}]""", title = "Usage"),
            card("b", "two", y = 0, sources = """[{"name":"three","url":"https://ha.example.com/z","every":"PT30S"}]"""),
        )
        val s = SourcePlan.sources(c, 7)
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
        val s = SourcePlan.sources(c, 7)
        assertEquals(listOf("two"), s.map { it.name }); assertEquals("elements[0].data.sources[1]", s.single().sourcePath)
    }

    @Test fun aCardThePhoneMayNotFetchForIsLeftOut() {
        val c = cfg(card("a", "home", """[{"name":"one","url":"https://ha.example.com/x"}]"""), card("b", "home", """[{"name":"one","url":"https://ha.example.com/x"}]""", y = 4))
        assertEquals(listOf("b"), SourcePlan.sources(c, 7) { it == "b" }.map { it.request.elementId })
    }

    @Test fun belowLevelSevenThereAreNoSources() {
        assertEquals(emptyList<Any>(), SourcePlan.sources(cfg(card("a", "home", """[{"name":"one","url":"https://ha.example.com/x"}]""")), 6))
    }
}
