package dev.nasawa.configlauncher.ui

import dev.nasawa.configlauncher.config.ConfigCodec
import dev.nasawa.configlauncher.config.Elements
import dev.nasawa.configlauncher.config.ParseResult
import dev.nasawa.configlauncher.consent.Consent
import dev.nasawa.configlauncher.consent.ConsentStore
import dev.nasawa.configlauncher.consent.ConsentUi
import dev.nasawa.configlauncher.hosted.HostedWidgets
import dev.nasawa.configlauncher.hosted.WidgetBindings
import dev.nasawa.configlauncher.model.LauncherConfig
import dev.nasawa.configlauncher.store.ConfigEngine
import dev.nasawa.configlauncher.store.LastGoodStore
import dev.nasawa.configlauncher.store.LocalFileSource
import dev.nasawa.configlauncher.store.StackSelectionStore
import dev.nasawa.configlauncher.store.StatusJson
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** #474 S3: Widget stack active-member rendering, device-local selection store, shared size cue, placeholders (WS-12..WS-15). */
class WidgetStackUiTest {
    @get:Rule val tmp = TemporaryFolder()

    private val awMember = """{"id":"m-weather","type":"appWidget","content":{"provider":{"package":"com.example.weather","class":".WeatherWidget"}}}"""
    private val awMember2 = """{"id":"m-cal","type":"appWidget","content":{"provider":{"package":"com.example.calendar","class":".CalWidget"}}}"""
    private val cardMember = """{"id":"m-status","type":"card","requires":6,"title":"Status","source":"status.example.com","capabilities":[{"kind":"ui.openUrl"}],"layouts":{"4x2":[{"type":"metric","label":"Monitors","value":"{data:monitors.summary}"}]}}"""

    private fun doc(elements: String) =
        """{"schemaVersion":1,"grid":{"columns":4,"rows":5},"pages":[{"id":"home","items":[]}],"elements":[$elements]}"""

    private fun stack(members: String, id: String = "stack-glance", x: Int = 0, y: Int = 2, w: Int = 4, h: Int = 2, extra: String = "") =
        """{"id":"$id","type":"widgetStack","requires":8,"page":"home","x":$x,"y":$y,"w":$w,"h":$h,"members":[$members]$extra}"""

    private fun ok(text: String, featureLevel: Int = Elements.FEATURE_LEVEL): LauncherConfig =
        when (val r = ConfigCodec.decode(text, featureLevel)) {
            is ParseResult.Ok -> r.config
            is ParseResult.Invalid -> throw AssertionError("expected valid, got: ${r.errors}")
        }

    private val providers = HostedWidgets.Providers { pkg, cls, _ ->
        when (pkg to cls) {
            "com.example.weather" to ".WeatherWidget" -> HostedWidgets.Facts("Weather", minW = 2, minH = 1, maxW = 4, maxH = 3)
            "com.example.calendar" to ".CalWidget" -> HostedWidgets.Facts("Calendar", minW = 4, minH = 3, maxW = 4, maxH = 4)
            else -> null
        }
    }

    @Test fun ws12SelectionPersistsAcrossRecreationReloadReorderAndDrivesStatusJson() = runBlocking {
        val selFile = File(tmp.newFolder("widgets"), "stack-selection.json")
        val store1 = StackSelectionStore(selFile)
        val c1 = ok(doc(stack("$awMember,$cardMember,$awMember2")))

        // Default is first shown member.
        assertEquals("m-weather", store1.active("stack-glance", listOf("m-weather", "m-status", "m-cal")))
        val initialVersion = store1.version.value

        // Select second member (card) and verify version bumps and persists to disk.
        store1.select("stack-glance", "m-status")
        assertEquals(initialVersion + 1, store1.version.value)
        assertTrue("persisted to device-local file", selFile.exists())

        // Recreate store from disk (simulates activity recreation / process restart).
        val store2 = StackSelectionStore(selFile)
        assertEquals("m-status", store2.saved("stack-glance"))

        // Reorder members in launcher.json: selection follows member ID, not index.
        val reordered = ok(doc(stack("$awMember2,$awMember,$cardMember")))
        val cs = ConsentStore(tmp.newFolder("c12"), clock = { 1000L })
        cs.allow("m-status", Consent.lines(Elements.walk(reordered).first { it.id == "m-status" }.element), reordered)
        val hosted = HostedWidgets.tiles(reordered, emptyMap(), providers)
        val stacks = WidgetStackUi.stacks(reordered, cs.report(reordered), hosted, "home", activeFor = store2::active)
        assertEquals(1, stacks.size)
        assertEquals(2, stacks[0].activeIndex)
        val active = stacks[0].active as WidgetStackUi.ActiveMember.LiveCard
        assertEquals("m-status", active.live.id)

        // Plugged into ConfigEngine.activeStackMember, status.json reflects live selection.
        val dir = tmp.newFolder("src12")
        val src = LocalFileSource(dir)
        src.file.writeText(doc(stack("$awMember,$cardMember,$awMember2")))
        val engine = ConfigEngine(src, LastGoodStore(tmp.newFolder("lg12")), stabilityMs = 0, clock = { 1000L }, consent = cs)
        engine.activeStackMember = { sid, members -> store2.active(sid, members) }
        engine.poll()
        val s1 = Json.parseToJsonElement(String(src.readSidecar("", StatusJson.FILE, 65536)!!, Charsets.UTF_8)).jsonObject
        assertEquals("m-status", s1["widgetStacks"]!!.jsonObject["stack-glance"]!!.jsonObject["active"]!!.jsonPrimitive.content)

        // Switch selection and refreshStatus -> status.json updates live.
        store2.select("stack-glance", "m-cal")
        engine.refreshStatus()
        val s2 = Json.parseToJsonElement(String(src.readSidecar("", StatusJson.FILE, 65536)!!, Charsets.UTF_8)).jsonObject
        assertEquals("m-cal", s2["widgetStacks"]!!.jsonObject["stack-glance"]!!.jsonObject["active"]!!.jsonPrimitive.content)
    }

    @Test fun ws13RemovedOrSkippedSelectedMemberFallsBackToFirstShown() {
        val selFile = File(tmp.newFolder("w13"), "stack-selection.json")
        val store = StackSelectionStore(selFile)
        store.select("stack-glance", "m-status")

        // Direct store check: absent member falls back to first shown member.
        assertEquals("m-weather", store.active("stack-glance", listOf("m-weather", "m-cal")))

        // Agent removes m-status -> falls back to first shown member (m-weather).
        val afterRemove = ok(doc(stack("$awMember,$awMember2")))
        val hosted = HostedWidgets.tiles(afterRemove, emptyMap(), providers)
        val stacks = WidgetStackUi.stacks(afterRemove, emptyList(), hosted, "home", activeFor = store::active)
        assertEquals(1, stacks.size)
        assertEquals(0, stacks[0].activeIndex)
        assertEquals("m-weather", (stacks[0].active as WidgetStackUi.ActiveMember.Hosted).tile.id)

        // Saved member becomes skipped (requires: 9) -> falls back to first shown member (m-cal).
        val skippedCard = """{"id":"m-status","type":"card","requires":9,"title":"Future","layouts":{"4x2":[{"type":"text","text":"hi"}]}}"""
        val withSkipped = ok(doc(stack("$skippedCard,$awMember2")))
        val hosted2 = HostedWidgets.tiles(withSkipped, emptyMap(), providers)
        val stacks2 = WidgetStackUi.stacks(withSkipped, emptyList(), hosted2, "home", activeFor = store::active)
        assertEquals(1, stacks2.size)
        assertEquals("m-cal", (stacks2[0].active as WidgetStackUi.ActiveMember.Hosted).tile.id)
    }

    @Test fun ws14SharedSizeAndMinMaxCueWhenActiveAndWarningPathAlwaysPresent() {
        // Stack is 4x2; m-weather (min 2x1..4x3) fits, m-cal (min 4x3) is below minH!
        val c = ok(doc(stack("$awMember,$awMember2", w = 4, h = 2)))
        val bindings = mapOf(
            "m-weather" to WidgetBindings.Binding(10, WidgetBindings.Provider("com.example.weather", ".WeatherWidget"), "personal", WidgetBindings.State.BOUND),
            "m-cal" to WidgetBindings.Binding(11, WidgetBindings.Provider("com.example.calendar", ".CalWidget"), "personal", WidgetBindings.State.BOUND),
        )
        val hosted = HostedWidgets.tiles(c, bindings, providers)

        // Warning path elements[0].members[1] is emitted regardless of which member is active.
        val warns = HostedWidgets.warnings(hosted)
        assertEquals(1, warns.size)
        assertTrue("warning uses elements[0].members[1]: ${warns[0]}", warns[0].startsWith("elements[0].members[1]"))

        // When m-weather is active: only m-weather is resolved, no size cue.
        val s1 = WidgetStackUi.stacks(c, emptyList(), hosted, "home", activeFor = { _, _, _ -> "m-weather" }).single()
        val h1 = s1.active as WidgetStackUi.ActiveMember.Hosted
        assertEquals("m-weather", h1.tile.id)
        assertEquals(Elements.Placement("home", 0, 2, 4, 2), h1.tile.placement)
        assertNull("in-range active member has no cue", h1.tile.range)

        // When m-cal is active: gets stack's 4x2 span and non-null §16.5 size cue!
        val s2 = WidgetStackUi.stacks(c, emptyList(), hosted, "home", activeFor = { _, _, _ -> "m-cal" }).single()
        val h2 = s2.active as WidgetStackUi.ActiveMember.Hosted
        assertEquals("m-cal", h2.tile.id)
        assertEquals(Elements.Placement("home", 0, 2, 4, 2), h2.tile.placement)
        assertNotNull("out-of-range active member shows §16.5 cue", h2.tile.range)
        assertTrue(h2.tile.range!!.below)
        assertEquals("elements[0].members[1]", h2.tile.path)
    }

    @Test fun ws15PlaceholdersRenderInsideStackAndAreNeverAutoSkipped() {
        val c = ok(doc(stack("$awMember,$cardMember")))
        val cs = ConsentStore(tmp.newFolder("c15"), clock = { 1000L })
        // m-weather has no binding (NEEDS_SETUP); m-status has no approval (NeedsApproval).
        val hosted = HostedWidgets.tiles(c, emptyMap(), providers)
        val report = cs.report(c)

        // Active m-weather stays NEEDS_SETUP placeholder (not auto-skipped).
        val sAw = WidgetStackUi.stacks(c, report, hosted, "home", activeFor = { _, _, _ -> "m-weather" }).single()
        val h = sAw.active as WidgetStackUi.ActiveMember.Hosted
        assertEquals("m-weather", h.tile.id)
        assertEquals(HostedWidgets.State.NEEDS_SETUP, h.tile.state)

        // Active m-status stays NeedsOk consent placeholder (not auto-skipped).
        val sCard = WidgetStackUi.stacks(c, report, hosted, "home", activeFor = { _, _, _ -> "m-status" }).single()
        val ph = sCard.active as WidgetStackUi.ActiveMember.ConsentPlaceholder
        assertEquals("m-status", ph.tile.id)
        assertEquals(ConsentUi.Reason.NeedsOk, ph.tile.reason)

        // Turned-off card stays Off placeholder (not auto-skipped).
        cs.turnOff("m-status")
        val sOff = WidgetStackUi.stacks(c, cs.report(c), hosted, "home", activeFor = { _, _, _ -> "m-status" }).single()
        assertEquals(ConsentUi.Reason.Off, (sOff.active as WidgetStackUi.ActiveMember.ConsentPlaceholder).tile.reason)

        // Disabled stack (enabled: false) is omitted from rendered stacks (even when a card member is first).
        val disabled = ok(doc(stack("$cardMember,$awMember", extra = ""","enabled":false""")))
        assertTrue(WidgetStackUi.stacks(disabled, cs.report(disabled), HostedWidgets.tiles(disabled, emptyMap(), providers), "home").isEmpty())
    }

    // ---- #474 Q04: corrupt stack-selection.json loads cleanly as empty ----

    @Test fun q04CorruptSelectionFileLoadsAsEmptyAndRecoversOnWrite() {
        val selFile = File(tmp.newFolder("w_q04"), "stack-selection.json")
        selFile.writeText("{not valid json")
        val store = StackSelectionStore(selFile)
        assertNull("corrupt file loads as empty", store.saved("stack-glance"))
        assertEquals("m-weather", store.active("stack-glance", listOf("m-weather", "m-status")))
        store.select("stack-glance", "m-status")
        val reloaded = StackSelectionStore(selFile)
        assertEquals("m-status", reloaded.saved("stack-glance"))
    }

    // ---- #474 S4 pure logic: WS-16, WS-17, WS-20/WS-27, WS-23 ----

    @Test fun ws16CycleWrapsAroundAndCrossfadeRespectsReducedMotion() {
        val ids = listOf("a", "b", "c")
        assertEquals("b", WidgetStackUi.nextMemberId(ids, "a"))
        assertEquals("c", WidgetStackUi.nextMemberId(ids, "b"))
        assertEquals("a", WidgetStackUi.nextMemberId(ids, "c"))
        assertEquals("c", WidgetStackUi.prevMemberId(ids, "a"))
        assertEquals("a", WidgetStackUi.prevMemberId(listOf("a"), "a"))
        assertEquals(150, WidgetStackUi.crossfadeMs(reducedMotion = false))
        assertEquals(0, WidgetStackUi.crossfadeMs(reducedMotion = true))
    }

    @Test fun ws17PillGeometrySizesAndOmittedAtOneMember() {
        val one = WidgetStackUi.pillGeometry(memberCount = 1, spanH = 2)
        assertFalse("dots hidden at 1 member", one.visible)

        val tall = WidgetStackUi.pillGeometry(memberCount = 3, spanH = 2)
        assertTrue(tall.visible)
        assertEquals(16, tall.pillHeightDp)
        assertEquals(6, tall.activeDotDp)
        assertEquals(5, tall.inactiveDotDp)
        assertEquals(6, tall.dotGapDp)
        assertEquals(4, tall.bottomOffsetDp)
        assertEquals(48, tall.hitHeightDp)
        assertEquals(tall.pillWidthDp + 16, tall.hitWidthDp)

        val short = WidgetStackUi.pillGeometry(memberCount = 3, spanH = 1)
        assertTrue(short.visible)
        assertTrue("h==1 hit height in 36..40 dp", short.hitHeightDp in 36..40)
        assertEquals(short.pillWidthDp + 8, short.hitWidthDp)
    }

    @Test fun ws20KeyboardDirectionIsRtlAware() {
        assertEquals(+1, WidgetStackUi.keyStepDelta(isLeft = false, rtl = false))
        assertEquals(-1, WidgetStackUi.keyStepDelta(isLeft = true, rtl = false))
        assertEquals(+1, WidgetStackUi.keyStepDelta(isLeft = true, rtl = true))
        assertEquals(-1, WidgetStackUi.keyStepDelta(isLeft = false, rtl = true))
    }

    @Test fun ws23SheetActionsOrderAndOmissionAtOneMember() {
        val live = WidgetStackUi.ActiveMember.LiveCard(ConsentUi.Live("m-status", Elements.Placement("home", 0, 2, 4, 2), "Status"))
        assertEquals(
            listOf(
                WidgetStackUi.StackSheetAction.PERMISSIONS,
                WidgetStackUi.StackSheetAction.RELOAD,
                WidgetStackUi.StackSheetAction.NEXT_WIDGET,
                WidgetStackUi.StackSheetAction.PREV_WIDGET,
                WidgetStackUi.StackSheetAction.REMOVE_MEMBER,
                WidgetStackUi.StackSheetAction.EDIT_LAYOUT,
                WidgetStackUi.StackSheetAction.RESIZE,
                WidgetStackUi.StackSheetAction.MOVE_TO,
                WidgetStackUi.StackSheetAction.REMOVE_STACK,
            ),
            WidgetStackUi.sheetActions(live, memberCount = 3, canReload = true, assisted = true),
        )

        val placeholder = WidgetStackUi.ActiveMember.ConsentPlaceholder(
            ConsentUi.Tile("m-status", Elements.Placement("home", 0, 2, 4, 2), "Status", ConsentUi.Reason.NeedsOk, null)
        )
        assertEquals(
            listOf(
                WidgetStackUi.StackSheetAction.REVIEW,
                WidgetStackUi.StackSheetAction.EDIT_LAYOUT,
                WidgetStackUi.StackSheetAction.RESIZE,
                WidgetStackUi.StackSheetAction.REMOVE_STACK,
            ),
            WidgetStackUi.sheetActions(placeholder, memberCount = 1, assisted = false),
        )
    }
}
