package dev.nasawa.configlauncher.config

import dev.nasawa.configlauncher.model.LauncherConfig
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

/** #474 S1: widgetStack schema, validation, 32-element cap, and older-level skip path (WS-1..WS-6). */
class WidgetStackTest {
    private val awMember = """{"id":"m-weather","type":"appWidget","content":{"provider":{"package":"com.example.weather","class":".WeatherWidget"}}}"""
    private val cardMember = """{"id":"m-status","type":"card","requires":6,"title":"Status","layouts":{"4x2":[{"type":"metric","label":"Monitors","value":"{data:monitors.summary}"}]}}"""

    private fun doc(elements: String, extraPage: String = "", grid: String = """{"columns":4,"rows":5}""") =
        """{"schemaVersion":1,"grid":$grid,"pages":[{"id":"home","items":[]$extraPage}],"elements":[$elements]}"""

    private fun stack(members: String, id: String = "stack-glance", requires: Int? = 8, y: Int = 2, extra: String = ""): String {
        val req = if (requires != null) """"requires":$requires,""" else ""
        return """{"id":"$id","type":"widgetStack",$req"page":"home","x":0,"y":$y,"w":4,"h":2,"members":[$members]$extra}"""
    }

    private fun ok(text: String, featureLevel: Int = Elements.FEATURE_LEVEL): LauncherConfig =
        when (val r = ConfigCodec.decode(text, featureLevel)) {
            is ParseResult.Ok -> r.config
            is ParseResult.Invalid -> throw AssertionError("expected valid, got: ${r.errors}")
        }

    private fun errors(text: String, featureLevel: Int = Elements.FEATURE_LEVEL): List<String> =
        when (val r = ConfigCodec.decode(text, featureLevel)) {
            is ParseResult.Invalid -> r.errors
            is ParseResult.Ok -> throw AssertionError("expected invalid, got Ok")
        }

    @Test fun ws1ValidMixedStackShownCellsReservedNoWarnings() {
        val c = ok(doc(stack("$awMember,$cardMember")))
        assertEquals(1, Elements.shown(c).size)
        assertEquals(WidgetStack, Elements.typeOf(c.elements!![0]))
        assertEquals(8, Elements.reserved(c, "home").size)
        assertTrue(Elements.warnings(c).isEmpty())
    }

    @Test fun ws6SingleMemberStackValidAndShown() {
        val c = ok(doc(stack(awMember)))
        assertEquals(1, Elements.shown(c).size)
        assertTrue(Elements.warnings(c).isEmpty())
    }

    @Test fun ws2ExactErrorSentences() {
        assertEquals(
            listOf("elements[0].members: a widget stack needs at least one member."),
            errors(doc(stack("")))
        )
        assertEquals(
            listOf("elements[0].members: a widget stack needs at least one member."),
            errors(doc("""{"id":"s1","type":"widgetStack","page":"home","x":0,"y":2,"w":4,"h":2}"""))
        )
        assertEquals(
            listOf("elements[0].members: a widget stack needs at least one member."),
            errors(doc("""{"id":"s1","type":"widgetStack","page":"home","x":0,"y":2,"w":4,"h":2,"members":{}}"""))
        )
        val nine = (1..9).joinToString(",") {
            """{"id":"m-$it","type":"appWidget","content":{"provider":{"package":"com.example.w","class":".W"}}}"""
        }
        assertEquals(
            listOf("elements[0].members: at most 8 members in a stack."),
            errors(doc(stack(nine)))
        )
        val nested = """{"id":"s-inner","type":"widgetStack","members":[$awMember]}"""
        assertEquals(
            listOf("elements[0].members[0]: stacks can't be nested."),
            errors(doc(stack(nested)))
        )
        val badType = """{"id":"m-app","type":"app","package":"com.example.app"}"""
        assertEquals(
            listOf("elements[0].members[0]: a stack holds appWidget and card members only."),
            errors(doc(stack(badType)))
        )
        val withPlacement = """{"id":"m-weather","type":"appWidget","page":"home","x":0,"y":2,"w":4,"h":2,"content":{"provider":{"package":"com.example.weather","class":".WeatherWidget"}}}"""
        assertEquals(
            listOf("elements[0].members[0]: a stack member has no placement; the stack sets the size."),
            errors(doc(stack(withPlacement)))
        )
        val withAnchor = """{"id":"m-weather","type":"appWidget","anchor":"top","content":{"provider":{"package":"com.example.weather","class":".WeatherWidget"}}}"""
        assertEquals(
            listOf("elements[0].members[0]: a stack member has no placement; the stack sets the size."),
            errors(doc(stack(withAnchor)))
        )
    }

    @Test fun ws3DuplicateIdsAcrossStackMembersAndElements() {
        val topAw = """{"id":"dup-id","type":"appWidget","requires":5,"page":"home","x":0,"y":0,"w":2,"h":1,"content":{"provider":{"package":"com.example.w","class":".W"}}}"""
        val memAw = """{"id":"dup-id","type":"appWidget","content":{"provider":{"package":"com.example.w","class":".W"}}}"""
        assertTrue(errors(doc("$topAw,${stack(memAw)}")).any { it.contains("""duplicate id "dup-id"""") })
        assertTrue(errors(doc(stack(memAw, id = "dup-id"))).any { it.contains("""duplicate id "dup-id"""") })
        assertTrue(errors(doc(stack("$memAw,$memAw"))).any { it.contains("""duplicate id "dup-id"""") })
    }

    @Test fun ws4ElementCapCountsStackAndMembers() {
        val bigGrid = """{"columns":12,"rows":12}"""
        fun topAw(i: Int) = """{"id":"w-$i","type":"appWidget","requires":5,"page":"home","x":${i % 12},"y":${i / 12},"w":1,"h":1,"content":{"provider":{"package":"com.example.w","class":".W"}}}"""
        fun memAw(i: Int) = """{"id":"m-$i","type":"appWidget","content":{"provider":{"package":"com.example.w","class":".W"}}}"""

        // 30 top-level + 1 stack + 3 members = 34 > 32 -> rejected
        val over = (0 until 30).map(::topAw) + stack((0 until 3).joinToString(",", transform = ::memAw), id = "s-cap", y = 10)
        assertEquals(
            listOf("elements: has 34 entries (counting stack members), at most 32 allowed"),
            errors(doc(over.joinToString(","), grid = bigGrid))
        )
        // 29 top-level + 1 stack + 2 members = 32 -> accepted
        val exact = (0 until 29).map(::topAw) + stack((0 until 2).joinToString(",", transform = ::memAw), id = "s-cap", y = 10)
        ok(doc(exact.joinToString(","), grid = bigGrid))
    }

    @Test fun ws5OlderFeatureLevelSkipsKeepsVerbatimAndReservesCells() {
        val rawWithReq = doc(stack("$awMember,$cardMember", requires = 8))
        val c7 = ok(rawWithReq, featureLevel = 7)
        assertTrue(Elements.shown(c7, featureLevel = 7).isEmpty())
        assertEquals(
            listOf("elements[0] needs feature level 8, but this Reflow Launcher supports up to 7, so it was skipped. It stays in the file. Update the app to show it."),
            Elements.warnings(c7, featureLevel = 7)
        )
        assertEquals(8, Elements.reserved(c7, "home").size)

        // Omitted requires on stack: level-7 launcher skips as unknown type and keeps verbatim on write
        val rawNoReq = doc("""{"members":[$awMember],"x-note":"keep","h":2,"w":4,"y":2,"x":0,"page":"home","type":"widgetStack","id":"stack-raw"}""")
        val c7NoReq = ok(rawNoReq, featureLevel = 7)
        assertTrue(Elements.shown(c7NoReq, featureLevel = 7).isEmpty())
        assertEquals(
            listOf("""elements[0]: type "widgetStack" isn't supported by this Reflow Launcher, so it was skipped. It stays in the file."""),
            Elements.warnings(c7NoReq, featureLevel = 7)
        )
        val writtenAt7 = ConfigCodec.encode(c7NoReq, featureLevel = 7)
        assertTrue("skipped stack kept verbatim", writtenAt7.indexOf("\"members\"") < writtenAt7.indexOf("\"id\": \"stack-raw\""))

        // Cells stay reserved: an app placed on the stack's cells is rejected at level 7 too
        val overlap = """{"schemaVersion":1,"grid":{"columns":4,"rows":5},"pages":[{"id":"home","items":[{"id":"a1","type":"app","package":"com.example.a","x":1,"y":2}]}],"elements":[${stack(awMember)}]}"""
        assertTrue(errors(overlap, featureLevel = 7).any { it.contains("overlaps") })
    }

    @Test fun memberRequiresAboveLevelIsSkippedAndOverridesOnMemberIdWarn() {
        val futureMem = """{"id":"m-future","type":"futureWidget","requires":9,"extra":true}"""
        val c = ok(doc(stack("$awMember,$futureMem"), extraPage = ""","overrides":{"m-weather":{"enabled":false},"stack-glance":{"enabled":false}}"""))
        assertEquals(
            listOf(
                "elements[0].members[1] needs feature level 9, but this Reflow Launcher supports up to 8, so it was skipped. It stays in the file. Update the app to show it.",
                """pages[0].overrides: "m-weather" is a stack member, so its override was ignored."""
            ),
            Elements.warnings(c)
        )
        val out = ConfigCodec.encode(c)
        val el = Json.parseToJsonElement(out).jsonObject["elements"]!!.jsonArray[0].jsonObject
        assertEquals(listOf("id", "type", "requires", "page", "x", "y", "w", "h", "members"), el.keys.toList())
    }

    @Test fun stackRequiresBelowEightAndAppWidgetMemberStyleRejected() {
        assertEquals(
            listOf("elements[0].requires: a widgetStack needs feature level 8 or higher"),
            errors(doc(stack(awMember, requires = 7)))
        )
        val styledAw = """{"id":"m-styled","type":"appWidget","style":{},"content":{"provider":{"package":"com.example.w","class":".W"}}}"""
        assertEquals(
            listOf("""elements[0].members[0]: appWidget "m-styled" doesn't support "style" yet. Remove it."""),
            errors(doc(stack(styledAw)))
        )
    }

    // ---- S1 boundary & verbatim nits (Grace review of #536) ----

    @Test fun eightMemberStackIsValidAndThirtyThreeCountedElementsRejected() {
        val bigGrid = """{"columns":12,"rows":12}"""
        val eight = (1..8).joinToString(",") {
            """{"id":"m-$it","type":"appWidget","content":{"provider":{"package":"com.example.w","class":".W"}}}"""
        }
        val c8 = ok(doc(stack(eight, y = 2), grid = bigGrid))
        assertEquals(8, WidgetStack.memberIds(c8.elements!![0]).size)

        fun topAw(i: Int) = """{"id":"w-$i","type":"appWidget","requires":5,"page":"home","x":${i % 12},"y":${i / 12},"w":1,"h":1,"content":{"provider":{"package":"com.example.w","class":".W"}}}"""
        fun memAw(i: Int) = """{"id":"m-$i","type":"appWidget","content":{"provider":{"package":"com.example.w","class":".W"}}}"""
        // 30 top-level + 1 stack + 2 members = 33 > 32 -> rejected (exact 33 boundary)
        val thirtyThree = (0 until 30).map(::topAw) + stack((0 until 2).joinToString(",", transform = ::memAw), id = "s-33", y = 10)
        assertEquals(
            listOf("elements: has 33 entries (counting stack members), at most 32 allowed"),
            errors(doc(thirtyThree.joinToString(","), grid = bigGrid))
        )
    }

    @Test fun skippedKnownTypeMemberKeepsOutOfOrderKeysVerbatim() {
        // Out-of-order appWidget member with requires: 9 (skipped inside stack): key order must survive ConfigCodec.encode verbatim.
        val futureAw = """{"content":{"provider":{"class":".W","package":"com.example.w"}},"requires":9,"type":"appWidget","id":"m-future-aw"}"""
        val c = ok(doc(stack("$awMember,$futureAw")))
        assertEquals(
            listOf("elements[0].members[1] needs feature level 9, but this Reflow Launcher supports up to 8, so it was skipped. It stays in the file. Update the app to show it."),
            Elements.warnings(c)
        )
        val out = ConfigCodec.encode(c)
        val skippedMem = Json.parseToJsonElement(out).jsonObject["elements"]!!.jsonArray[0].jsonObject["members"]!!.jsonArray[1].jsonObject
        assertEquals(listOf("content", "requires", "type", "id"), skippedMem.keys.toList())
    }
}
