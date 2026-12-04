package dev.nasawa.configlauncher.card

import dev.nasawa.configlauncher.card.CardResolve.EnglishWords
import dev.nasawa.configlauncher.card.CardResolve.NONE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CardResolveTest {
    private fun spec(nodes: String, caps: String = """[{"kind":"data.file"},{"kind":"ui.reload"}]""", extra: String = "") = CardFixtures.spec(
        """{"id":"w-x","type":"card","requires":6,"page":"home","x":0,"y":0,"w":4,"h":3,"capabilities":$caps$extra,"layouts":{"4x3":$nodes}}""")

    private fun resolve(s: CardSpec.Spec, data: String?) = CardResolve.nodes(s, s.layouts.single().nodes, CardFixtures.env(data), EnglishWords)

    // ---- both §8 examples parse and resolve

    private val statusData = """{"updatedAt":"2026-10-19T08:38:00-06:00","monitors":{"summary":"11/12","status":"warn"},
        "blog":{"title":"Maintenance window","excerpt":"Tonight","url":"https://status.example.com/blog/1"},
        "site_a":{"value":"up","status":"ok"},"site_b":{"value":"down","status":"error"},"unhealthy":{"text":"Label Printer","status":"error"}}"""

    @Test fun example1ResolvesAtItsSpan() {
        val s = CardSpec.parse(CardFixtures.card("card-status", "w-status"))!!
        assertEquals("4x5", CardResolve.chooseLayout(s.layouts, 4, 5)!!.key)
        val rs = CardResolve.nodes(s, CardResolve.chooseLayout(s.layouts, 4, 5)!!.nodes, CardFixtures.env(statusData), EnglishWords)
        val flat = CardResolve.flatten(rs)
        val metrics = flat.filterIsInstance<CardResolve.Metric>()
        assertEquals(listOf("Site A, up", "Site B, down", "Monitors, 11/12"), metrics.map { it.spoken })
        assertEquals(listOf("ok", "error", "warn"), metrics.map { it.tone })
        assertEquals("Maintenance window", flat.filterIsInstance<CardResolve.Text>().first { it.role == CardSizing.Role.Title }.text)
        assertEquals(CardSpec.Tap.OpenUrl("{data:blog.url}"), (rs.first() as CardResolve.Group).tap)
    }

    @Test fun example1AtItsSmallestLayout() {
        val s = CardSpec.parse(CardFixtures.card("card-status", "w-status"))!!
        assertEquals("2x2", CardResolve.chooseLayout(s.layouts, 2, 2)!!.key)
        assertEquals("2x2", CardResolve.chooseLayout(s.layouts, 3, 4)!!.key)
        assertEquals("4x5", CardResolve.chooseLayout(s.layouts, 6, 6)!!.key)
        // Smaller than every layout: the smallest is used (the renderer drops by priority).
        assertEquals("2x2", CardResolve.chooseLayout(s.layouts, 1, 1)!!.key)
    }

    @Test fun example2ResolvesTicksWithPositionTones() {
        val s = CardSpec.parse(CardFixtures.card("card-usage", "w-usage"))!!
        val rs = CardResolve.nodes(s, s.layouts.single().nodes, CardFixtures.env(CardFixtures.USAGE_DATA), EnglishWords)
        val bars = rs.filterIsInstance<CardResolve.Progress>()
        assertEquals(listOf("ctx", "5h", "7d"), bars.map { it.label })
        assertTrue(bars.all { it.ticks && it.positionTones })
        assertEquals(79.4, bars[0].percent!!, 1e-9)
        assertEquals("ctx, 79 percent", bars[0].spoken)
        val mono = rs.filterIsInstance<CardResolve.Text>()
        assertTrue(mono.all { it.mono && it.align == "end" && it.role == CardSizing.Role.Caption })
        assertEquals("status: idle", mono.last().text)
        assertEquals("up 13m", mono.first().text)
    }

    @Test fun example2HeaderlessAndFileOnly() {
        val s = CardSpec.parse(CardFixtures.card("card-usage", "w-usage"))!!
        assertEquals(false, CardChrome.headerShown(s))
        assertEquals(2, s.layers.size)
        assertTrue(s.layers[0] is CardSpec.Layer.Picture)
    }

    // ---- empty is not drawn, missing is a dash

    @Test fun missingPathShowsADashAndAnEmptyStringIsNotDrawn() {
        val rs = resolve(spec("""[{"type":"text","text":"{data:a}"},{"type":"text","text":"{data:b}"},{"type":"metric","value":"{data:c}"},{"type":"metric","value":"{data:a}"}]"""),
            """{"b":""}""")
        assertEquals(listOf("—"), rs.filterIsInstance<CardResolve.Text>().map { it.text })
        assertEquals(listOf("—", "—"), rs.filterIsInstance<CardResolve.Metric>().map { it.value })
    }

    @Test fun aContainerWhoseChildrenAreAllNotDrawnDisappears() {
        val rs = resolve(spec("""[{"type":"row","children":[{"type":"text","text":"{data:b}"}]},{"type":"text","text":"x"}]"""), """{"b":""}""")
        assertEquals(1, rs.size)
    }

    // ---- status dot on text and metric

    @Test fun statusDotOnTextFromATemplate() {
        val rs = resolve(spec("""[{"type":"text","text":"Printer","status":"{data:s}"},{"type":"text","text":"x","status":"bogus"},{"type":"text","text":"y"}]"""), """{"s":"error"}""")
        assertEquals(listOf("error", NONE, NONE), rs.map { (it as CardResolve.Text).status })
    }

    @Test fun metricThresholdsColourTheDotFromTheNumber() {
        val s = spec("""[{"type":"metric","value":"{data:n}","thresholds":[{"from":0,"tone":"ok"},{"from":75,"tone":"warn"},{"from":90,"tone":"error"}]}]""")
        fun tone(n: Int) = (resolve(s, """{"n":$n}""").single() as CardResolve.Metric).tone
        assertEquals("ok", tone(74)); assertEquals("warn", tone(75)); assertEquals("error", tone(90))
    }

    @Test fun anExplicitStatusBeatsThresholds() {
        val s = spec("""[{"type":"metric","value":"{data:n}","status":"ok","thresholds":[{"from":0,"tone":"error"}]}]""")
        assertEquals("ok", (resolve(s, """{"n":99}""").single() as CardResolve.Metric).tone)
    }

    // ---- progress

    @Test fun progressPercentUsesMax() {
        val s = spec("""[{"type":"progress","label":"ctx","value":"{data:n}","max":200}]""")
        assertEquals(50.0, (resolve(s, """{"n":100}""").single() as CardResolve.Progress).percent!!, 1e-9)
    }

    @Test fun progressMissingValueIsAnEmptyTrack() {
        val p = resolve(spec("""[{"type":"progress","label":"ctx","value":"{data:n}"}]"""), "{}").single() as CardResolve.Progress
        assertNull(p.percent); assertEquals("ctx", p.spoken)
    }

    @Test fun progressByValueColoursTheWholeFillFromItsPercent() {
        val s = spec("""[{"type":"progress","value":"{data:n}","max":100,"thresholds":[{"from":0,"tone":"accent"},{"from":75,"tone":"warn"}]}]""")
        assertEquals("warn", (resolve(s, """{"n":75}""").single() as CardResolve.Progress).tone)
        assertEquals("accent", (resolve(s, """{"n":74}""").single() as CardResolve.Progress).tone)
    }

    @Test fun progressCountAndSegmentsAreClamped() {
        val p = resolve(spec("""[{"type":"progress","value":"1","style":"ticks","count":5},{"type":"progress","value":"1","style":"ticks","count":500},{"type":"progress","value":"1","segments":99}]"""), null)
            .map { it as CardResolve.Progress }
        assertEquals(10, p[0].count); assertEquals(120, p[1].count); assertEquals(20, p[2].segments)
    }

    // ---- list

    private val listSpec = spec("""[{"type":"list","label":"Unhealthy monitors","items":"{data:unhealthy}","maxItems":"auto"}]""")

    @Test fun listRowsAndTalkBack() {
        val l = resolve(listSpec, """{"unhealthy":[{"text":"Label Printer","caption":"down","status":"error"}]}""").single() as CardResolve.ListR
        assertEquals(1, l.rows.size)
        assertEquals("Unhealthy monitors, list, 1 item. Label Printer, down", l.spoken)
        assertTrue(l.maxItems == null)
    }

    @Test fun listAcceptsPlainStringsAndSkipsJunkRows() {
        val l = resolve(listSpec, """{"unhealthy":["a",7,{"nope":1},null,[1],""]}""").single() as CardResolve.ListR
        assertEquals(listOf("a", "7"), l.rows.map { it.text })
    }

    @Test fun emptyListShowsEmptyTextWithTheDefault() {
        val l = resolve(listSpec, """{"unhealthy":[]}""").single() as CardResolve.ListR
        assertEquals("Nothing to show", l.emptyText)
        val custom = spec("""[{"type":"list","items":"{data:u}","emptyText":"All monitors up"}]""")
        assertEquals("All monitors up", (resolve(custom, """{"u":[]}""").single() as CardResolve.ListR).emptyText)
        assertEquals("Nothing to show", (resolve(listSpec, "{}").single() as CardResolve.ListR).emptyText)
    }

    @Test fun maxItemsIsAnInteger() {
        val l = resolve(spec("""[{"type":"list","items":"{data:u}","maxItems":2}]"""), """{"u":["a","b","c"]}""").single() as CardResolve.ListR
        assertEquals(2, l.maxItems); assertEquals(3, l.rows.size)
    }

    // ---- buttons and taps

    @Test fun aReloadButtonIsSpokenAsReloadDataWithoutTheRoleWord() {
        val b = resolve(spec("""[{"type":"button","label":"Reload","icon":"refresh","tap":{"kind":"ui.reload"}}]"""), null).single() as CardResolve.ButtonR
        assertEquals("Reload", b.label)
        assertEquals("Reload data", b.spoken)
    }

    @Test fun aButtonWhoseActionIsNotAllowedIsHiddenNeverGreyed() {
        val s = spec("""[{"type":"button","label":"Open","tap":{"kind":"ui.openApp","package":"com.example.app"}}]""", caps = """[{"kind":"data.file"}]""")
        assertTrue(resolve(s, null).isEmpty())
        val ok = spec("""[{"type":"button","label":"Open","tap":{"kind":"ui.openApp","package":"com.example.app"}}]""",
            caps = """[{"kind":"ui.openApp","packages":["com.example.app"]}]""")
        assertEquals(1, resolve(ok, null).size)
        val wrongPkg = spec("""[{"type":"button","label":"Open","tap":{"kind":"ui.openApp","package":"com.example.other"}}]""",
            caps = """[{"kind":"ui.openApp","packages":["com.example.app"]}]""")
        assertTrue(resolve(wrongPkg, null).isEmpty())
    }

    @Test fun maxLinesDefaultsToOneAndIsHeldInRange() {
        val rs = resolve(spec("""[{"type":"text","text":"a"},{"type":"text","text":"b","maxLines":4}]"""), null).map { it as CardResolve.Text }
        assertEquals(listOf(1, 4), rs.map { it.maxLines })
    }

    @Test fun layoutOfEqualAreaPrefersTheWiderOne() {
        val s = spec("[]").copy(layouts = listOf(CardSpec.Layout(2, 4, "2x4", emptyList()), CardSpec.Layout(4, 2, "4x2", emptyList())))
        assertEquals("4x2", CardResolve.chooseLayout(s.layouts, 4, 4)!!.key)
    }

    @Test fun englishWordsMoreIsAPlural() {
        assertEquals("1 more item", EnglishWords.more(1))
        assertEquals("2 more items", EnglishWords.more(2))
        assertEquals("0 more items", EnglishWords.more(0))
    }

    @Test fun englishWordsHiddenUsesTheLabelNotTheButtonForm() {
        assertEquals("Open blog, not shown", EnglishWords.hidden("Open blog"))
    }

    @Test fun labelOfAButtonIsTheLabelAndATileIsItsInnerText() {
        val caps = """[{"kind":"data.file"},{"kind":"ui.openUrl"}]"""
        val button = resolve(spec("""[{"type":"button","label":"Open blog","tap":{"kind":"ui.openUrl","url":"https://status.example.com/"}}]""", caps = caps), null).single()
        assertEquals("Open blog", CardResolve.labelOf(button))
        assertEquals("Open blog", button.spoken)
        val tile = resolve(spec("""[{"type":"tile","tap":{"kind":"ui.openUrl","url":"https://status.example.com/post"},"children":[{"type":"text","text":"Latest on status.example.com"},{"type":"text","text":"Friday evening"}]}]""", caps = caps), null).single()
        assertEquals("Latest on status.example.com. Friday evening", CardResolve.labelOf(tile))
        assertEquals(listOf(tile), CardResolve.tappable(listOf(tile)))
    }

    @Test fun englishWordsButtonIsTheLabelOnly() {
        assertEquals("Refresh", EnglishWords.button("Refresh"))
        assertEquals("Reload data", EnglishWords.reload())
        assertEquals("Open metrics.example.com", EnglishWords.openLink("metrics.example.com"))
        assertEquals("Open link", EnglishWords.openLink(null))
        assertEquals("Open link", EnglishWords.openLink(""))
    }

    @Test fun anUnlabelledOpenUrlIconIsSpokenAsOpenHostNeverPathOrQuery() {
        val caps = """[{"kind":"data.file"},{"kind":"ui.openUrl"}]"""
        val icon = resolve(spec("""[{"type":"icon","name":"open_in_new","tap":{"kind":"ui.openUrl","url":"https://metrics.example.com/path?q=1"}}]""", caps = caps), null).single() as CardResolve.IconR
        assertNull(icon.label)
        assertEquals("Open metrics.example.com", icon.spoken)
    }

    @Test fun anOpenUrlIconWithNoHostIsSpokenAsOpenLink() {
        val caps = """[{"kind":"data.file"},{"kind":"ui.openUrl"}]"""
        val missing = resolve(spec("""[{"type":"icon","name":"open_in_new","tap":{"kind":"ui.openUrl","url":"{data:missing}"}}]""", caps = caps), """{}""").single() as CardResolve.IconR
        assertEquals("Open link", missing.spoken)
        val blocked = resolve(spec("""[{"type":"icon","name":"open_in_new","tap":{"kind":"ui.openUrl","url":"javascript:alert(1)"}}]""", caps = caps), null).single() as CardResolve.IconR
        assertEquals("Open link", blocked.spoken)
    }

    @Test fun anOpenUrlIconWithUserinfoOrIpv6PinsHostOrOpenLink() {
        val caps = """[{"kind":"data.file"},{"kind":"ui.openUrl"}]"""
        val userinfo = resolve(spec("""[{"type":"icon","name":"open_in_new","tap":{"kind":"ui.openUrl","url":"https://user:s3cret@metrics.example.com/path"}}]""", caps = caps), null).single() as CardResolve.IconR
        assertEquals("Open metrics.example.com", userinfo.spoken)
        assertFalse(userinfo.spoken!!.contains("user") || userinfo.spoken!!.contains("s3cret"))
        val idn = resolve(spec("""[{"type":"icon","name":"open_in_new","tap":{"kind":"ui.openUrl","url":"https://münchen.example.com/status"}}]""", caps = caps), null).single() as CardResolve.IconR
        assertEquals("Open xn--mnchen-3ya.example.com", idn.spoken)
        val ipv4 = resolve(spec("""[{"type":"icon","name":"open_in_new","tap":{"kind":"ui.openUrl","url":"http://192.168.1.5/health"}}]""", caps = caps), null).single() as CardResolve.IconR
        assertEquals("Open 192.168.1.5", ipv4.spoken)
        val lan = resolve(spec("""[{"type":"icon","name":"open_in_new","tap":{"kind":"ui.openUrl","url":"http://nas.local/"}}]""", caps = caps), null).single() as CardResolve.IconR
        assertEquals("Open nas.local", lan.spoken)
        val ipv6 = resolve(spec("""[{"type":"icon","name":"open_in_new","tap":{"kind":"ui.openUrl","url":"https://[2001:db8::1]/metrics"}}]""", caps = caps), null).single() as CardResolve.IconR
        assertEquals("Open link", ipv6.spoken)
    }
}
