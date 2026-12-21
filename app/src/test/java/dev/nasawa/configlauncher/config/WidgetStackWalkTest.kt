package dev.nasawa.configlauncher.config

import dev.nasawa.configlauncher.card.CardContrast
import dev.nasawa.configlauncher.consent.Consent
import dev.nasawa.configlauncher.consent.ConsentStore
import dev.nasawa.configlauncher.consent.ConsentUi
import dev.nasawa.configlauncher.hosted.HostedWidgets
import dev.nasawa.configlauncher.hosted.WidgetBindings
import dev.nasawa.configlauncher.model.Edit
import dev.nasawa.configlauncher.model.Edits
import dev.nasawa.configlauncher.model.ElementEdits
import dev.nasawa.configlauncher.model.LauncherConfig
import dev.nasawa.configlauncher.store.ConfigEngine
import dev.nasawa.configlauncher.store.LastGoodStore
import dev.nasawa.configlauncher.store.LocalFileSource
import dev.nasawa.configlauncher.store.StatusJson
import dev.nasawa.configlauncher.ui.ElementUndo
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** #474 S2: shared element + member walk, bindings, consent, status.json, edits & Undo (WS-7..WS-11). */
class WidgetStackWalkTest {
    @get:Rule val tmp = TemporaryFolder()

    private val awMember = """{"id":"m-weather","type":"appWidget","content":{"provider":{"package":"com.example.weather","class":".WeatherWidget"}}}"""
    private val awMember2 = """{"id":"m-cal","type":"appWidget","content":{"provider":{"package":"com.example.calendar","class":".CalWidget"}}}"""
    private val cardMember = """{"id":"m-status","type":"card","requires":6,"title":"Status","source":"status.example.com","capabilities":[{"kind":"ui.openUrl"}],"layouts":{"4x2":[{"type":"metric","label":"Monitors","value":"{data:monitors.summary}"}]}}"""

    private fun doc(elements: String, extraPages: String = "") =
        """{"schemaVersion":1,"grid":{"columns":4,"rows":5},"pages":[{"id":"home","items":[]}$extraPages],"elements":[$elements]}"""

    private fun stack(members: String, id: String = "stack-glance", requires: Int = 8, x: Int = 0, y: Int = 2, w: Int = 4, h: Int = 2, extra: String = "") =
        """{"id":"$id","type":"widgetStack","requires":$requires,"page":"home","x":$x,"y":$y,"w":$w,"h":$h,"members":[$members]$extra}"""

    private fun ok(text: String, featureLevel: Int = Elements.FEATURE_LEVEL): LauncherConfig =
        when (val r = ConfigCodec.decode(text, featureLevel)) {
            is ParseResult.Ok -> r.config
            is ParseResult.Invalid -> throw AssertionError("expected valid, got: ${r.errors}")
        }

    private class FakeHost(initial: Set<Int> = emptySet()) : WidgetBindings.Host {
        val allocated = initial.toMutableSet()
        val deleted = mutableListOf<Int>()
        override fun ids(): IntArray = allocated.toIntArray()
        override fun delete(appWidgetId: Int) { deleted += appWidgetId; allocated -= appWidgetId }
    }

    private fun bindingHold(wb: WidgetBindings) = object : ElementUndo.Hold {
        override fun hold(id: String) = wb.hold(id)
        override fun restore(id: String) = wb.restore(id)
        override fun release(id: String) = wb.release(id)
        override fun holdToken(id: String) = wb.holdToken(id)
        override fun release(id: String, token: Long) = wb.release(id, token)
        override fun setAside(id: String) = wb.setAside(id)
    }

    private fun consentHold(cs: ConsentStore) = object : ElementUndo.Hold {
        override fun hold(id: String) = cs.hold(id)
        override fun restore(id: String) = cs.restore(id)
        override fun release(id: String) = cs.release(id)
        override fun holdToken(id: String) = cs.holdToken(id)
        override fun release(id: String, token: Long) = cs.release(id, token)
        override fun setAside(id: String) = cs.setAside(id)
    }

    @Test fun walkYieldsTopLevelAndStackMembersWithEffectivePlacementAndSkipState() {
        val futureMem = """{"id":"m-future","type":"futureWidget","requires":9,"extra":true}"""
        val c = ok(doc(stack("$awMember,$cardMember,$futureMem")))
        val walked = Elements.walk(c)
        assertEquals(listOf("stack-glance", "m-weather", "m-status", "m-future"), walked.map { it.id })
        assertEquals(listOf("elements[0]", "elements[0].members[0]", "elements[0].members[1]", "elements[0].members[2]"), walked.map { it.path })
        assertEquals(listOf(null, "stack-glance", "stack-glance", "stack-glance"), walked.map { it.stackId })
        assertEquals(listOf(true, true, true, false), walked.map { it.shown })
        assertEquals(Elements.Placement("home", 0, 2, 4, 2), walked[1].placement)

        // At feature level 7: container and all members have shown == false, still yielded for GC protection.
        val walked7 = Elements.walk(c, featureLevel = 7)
        assertEquals(listOf(false, false, false, false), walked7.map { it.shown })
    }

    @Test fun ws7MemberWidgetBindingSurvivesReloadReorderRestartAndSkippedStack() {
        val dir = tmp.newFolder("bindings")
        val host = FakeHost(setOf(101))
        val wb = WidgetBindings(dir, host)
        val b = WidgetBindings.Binding(101, WidgetBindings.Provider("com.example.weather", ".WeatherWidget"), "personal", WidgetBindings.State.BOUND)
        wb.put("m-weather", b)

        val c1 = ok(doc(stack("$awMember,$cardMember")))
        wb.settle(c1)
        assertEquals(b, wb.binding("m-weather"))
        assertTrue(host.deleted.isEmpty())

        // Reorder members: binding stays.
        val cReordered = ok(doc(stack("$cardMember,$awMember")))
        wb.settle(cReordered)
        assertEquals(b, wb.binding("m-weather"))
        assertTrue(host.deleted.isEmpty())

        // Simulate restart: new WidgetBindings reading the same dir + settle.
        val wb2 = WidgetBindings(dir, host)
        wb2.settle(cReordered)
        assertEquals(b, wb2.binding("m-weather"))

        // HostedWidgets.tiles produces a BOUND tile with stack placement, stackId, and member path.
        val providers = HostedWidgets.Providers { pkg, cls, _ ->
            if (pkg == "com.example.weather" && cls == ".WeatherWidget") HostedWidgets.Facts("Weather", minW = 5, minH = 2) else null
        }
        val tiles = HostedWidgets.tiles(cReordered, wb2.all(), providers)
        assertEquals(1, tiles.size)
        assertEquals("m-weather", tiles[0].id)
        assertEquals("stack-glance", tiles[0].stackId)
        assertEquals("elements[0].members[1]", tiles[0].path)
        assertEquals(HostedWidgets.State.BOUND, tiles[0].state)
        assertEquals(Elements.Placement("home", 0, 2, 4, 2), tiles[0].placement)
        // Size warning uses member path elements[0].members[1]
        assertEquals(
            listOf("elements[0].members[1]: size 4×2 is below the provider's minimum 5×2. Shown at 4×2 anyway."),
            HostedWidgets.warnings(tiles)
        )

        // Skipped stack (requires 9) keeps member binding untouched.
        val cSkipped = ok(doc(stack("$awMember,$cardMember", requires = 9)))
        wb2.settle(cSkipped)
        assertEquals(b, wb2.binding("m-weather"))
        assertTrue(host.deleted.isEmpty())
    }

    @Test fun ws8MemberCardApprovalSurvivesReloadMoveResizeAndReorder() {
        val dir = tmp.newFolder("consent")
        val cs = ConsentStore(dir, clock = { 1000L })
        val c1 = ok(doc(stack("$awMember,$cardMember")))
        cs.settle(c1)

        // Member card starts needing approval (ui.openUrl with source).
        val rep0 = cs.report(c1)
        assertEquals(1, rep0.size)
        assertEquals("m-status", rep0[0].id)
        assertEquals("elements[0].members[1]", rep0[0].path)
        assertEquals(Consent.State.NeedsApproval, rep0[0].state)

        // ConsentUi.open and ConsentUi.review find member cards and resolve stack placement.
        val opened = ConsentUi.open(c1, rep0, cs::entry, "m-status")
        assertNotNull(opened)
        val review = ConsentUi.review(c1, rep0, cs.entries())
        assertEquals(1, review.needs.size)
        assertEquals(ConsentUi.Where(1, 4, 2), review.needs[0].where)

        // Approve member card.
        assertTrue(cs.allow("m-status", rep0[0].lines, c1))
        assertEquals(Consent.State.Allowed, cs.report(c1)[0].state)

        // Move the stack, resize the stack, reorder members, and reload: approval survives.
        val moved = Edits.apply(c1, Edit.MoveElement("stack-glance", "home", 0, 0)).also { assertTrue(it.applied) }.config
        val resized = Edits.apply(moved, Edit.ResizeElement("stack-glance", 3, 2)).also { assertTrue(it.applied) }.config
        cs.settle(resized)
        assertEquals(Consent.State.Allowed, cs.report(resized)[0].state)

        val reordered = ok(doc(stack("$cardMember,$awMember", x = 0, y = 0, w = 3, h = 2)))
        cs.settle(reordered)
        assertEquals(Consent.State.Allowed, cs.report(reordered)[0].state)

        // CardContrast.warnings uses member path (empty for default card without bad contrast, verified no crash).
        assertTrue(CardContrast.warnings(reordered, dark = false) { null }.isEmpty())
    }

    @Test fun ws9RemoveWholeStackAndUndoRestoresMembersBindingsAndApprovals() = runBlocking {
        val host = FakeHost(setOf(201))
        val wb = WidgetBindings(tmp.newFolder("b9"), host)
        val cs = ConsentStore(tmp.newFolder("c9"), clock = { 2000L })
        var cfg = ok(doc(stack("$awMember,$cardMember")))
        val b = WidgetBindings.Binding(201, WidgetBindings.Provider("com.example.weather", ".WeatherWidget"), "personal", WidgetBindings.State.BOUND)
        wb.put("m-weather", b)
        cs.settle(cfg)
        val lines = cs.report(cfg)[0].lines
        assertTrue(cs.allow("m-status", lines, cfg))
        wb.settle(cfg)

        val undo = ElementUndo(
            config = { cfg },
            edit = { e ->
                val r = Edits.apply(cfg, e)
                if (r.applied) { cfg = r.config; wb.settle(cfg); cs.settle(cfg) }
                r.applied
            },
            holds = listOf(bindingHold(wb), consentHold(cs)),
            keep = { e, onKept, _ ->
                val r = Edits.apply(cfg, e)
                if (r.applied) { onKept(); cfg = r.config; wb.settle(cfg); cs.settle(cfg) }
                r.applied
            },
        )

        // Remove whole stack: stack gone, binding and approval held/set-aside (host ID not deleted!).
        val removed = undo.remove("stack-glance")
        assertNotNull(removed)
        assertTrue(cfg.elements.orEmpty().isEmpty())
        assertTrue("host ID must be held, not deleted", host.deleted.isEmpty())
        assertNull(wb.binding("m-weather"))
        assertNull(cs.entry("m-status"))

        // Undo within window: stack + both members' bindings and approvals are back!
        assertEquals(ElementUndo.Undone.Same, undo.undo(removed!!))
        assertEquals(1, cfg.elements!!.size)
        assertEquals(b, wb.binding("m-weather"))
        assertEquals(Consent.State.Allowed, cs.report(cfg)[0].state)
        assertTrue(host.deleted.isEmpty())

        // Remove again and let window expire (release): binding freed and approval GC'd.
        val removed2 = undo.remove("stack-glance")!!
        undo.release(removed2)
        assertEquals(listOf(201), host.deleted)
        assertNull(cs.entry("m-status"))
    }

    @Test fun ws10RemoveSingleMemberAndUndoRestoresMemberInPlaceWithBindingAndApproval() = runBlocking {
        val host = FakeHost(setOf(301))
        val wb = WidgetBindings(tmp.newFolder("b10"), host)
        val cs = ConsentStore(tmp.newFolder("c10"), clock = { 3000L })
        var cfg = ok(doc(stack("$awMember,$cardMember,$awMember2")))
        val b = WidgetBindings.Binding(301, WidgetBindings.Provider("com.example.weather", ".WeatherWidget"), "personal", WidgetBindings.State.BOUND)
        wb.put("m-weather", b)
        cs.settle(cfg)
        val lines = cs.report(cfg)[0].lines
        assertTrue(cs.allow("m-status", lines, cfg))
        wb.settle(cfg)

        val undo = ElementUndo(
            config = { cfg },
            edit = { e ->
                val r = Edits.apply(cfg, e)
                if (r.applied) { cfg = r.config; wb.settle(cfg); cs.settle(cfg) }
                r.applied
            },
            holds = listOf(bindingHold(wb), consentHold(cs)),
            keep = { e, onKept, _ ->
                val r = Edits.apply(cfg, e)
                if (r.applied) { onKept(); cfg = r.config; wb.settle(cfg); cs.settle(cfg) }
                r.applied
            },
        )

        // Remove middle member (m-status, index 1): stack stays with 2 members; m-weather untouched; m-status approval held.
        val rmCard = undo.removeMember("stack-glance", "m-status")
        assertNotNull(rmCard)
        assertEquals(listOf("m-weather", "m-cal"), WidgetStack.memberIds(cfg.elements!![0]))
        assertEquals(b, wb.binding("m-weather"))
        assertNull(cs.entry("m-status"))

        // Undo: m-status returns to index 1 with its approval intact!
        assertEquals(ElementUndo.MemberUndone.Restored, undo.undoMember(rmCard!!))
        assertEquals(listOf("m-weather", "m-status", "m-cal"), WidgetStack.memberIds(cfg.elements!![0]))
        assertEquals(Consent.State.Allowed, cs.report(cfg)[0].state)

        // Remove first member (m-weather, index 0) and Undo: returns to index 0 with binding intact!
        val rmAw = undo.removeMember("stack-glance", "m-weather")!!
        assertEquals(listOf("m-status", "m-cal"), WidgetStack.memberIds(cfg.elements!![0]))
        assertTrue(host.deleted.isEmpty())
        assertEquals(ElementUndo.MemberUndone.Restored, undo.undoMember(rmAw))
        assertEquals(listOf("m-weather", "m-status", "m-cal"), WidgetStack.memberIds(cfg.elements!![0]))
        assertEquals(b, wb.binding("m-weather"))

        // Removing the only member of a 1-member stack deletes the stack (§5), and Undo brings stack + member back.
        cfg = ok(doc(stack(awMember)))
        wb.settle(cfg)
        val rmLast = undo.removeMember("stack-glance", "m-weather")!!
        assertTrue("0-member stack deleted", cfg.elements.orEmpty().isEmpty())
        assertTrue(Elements.reserved(cfg, "home").isEmpty())
        assertTrue(host.deleted.isEmpty())
        assertEquals(ElementUndo.MemberUndone.Restored, undo.undoMember(rmLast))
        assertEquals(1, cfg.elements!!.size)
        assertEquals(b, wb.binding("m-weather"))
    }

    @Test fun ws11StatusJsonIncludesMemberAppWidgetsConsentAndWidgetStacks() = runBlocking {
        val dir = tmp.newFolder("src11")
        val src = LocalFileSource(dir)
        src.file.writeText(doc(stack("$awMember,$cardMember")))
        val cs = ConsentStore(tmp.newFolder("c11"), clock = { 4000L })
        val host = FakeHost(setOf(401))
        val wb = WidgetBindings(tmp.newFolder("b11"), host)
        wb.put("m-weather", WidgetBindings.Binding(401, WidgetBindings.Provider("com.example.weather", ".WeatherWidget"), "personal", WidgetBindings.State.BOUND))
        val providers = HostedWidgets.Providers { pkg, cls, _ ->
            if (pkg == "com.example.weather" && cls == ".WeatherWidget") HostedWidgets.Facts("Weather") else null
        }
        val engine = ConfigEngine(src, LastGoodStore(tmp.newFolder("lg11")), stabilityMs = 0, clock = { 4000L }, consent = cs, bindings = wb)
        engine.appWidgets = object : dev.nasawa.configlauncher.hosted.AppWidgetStatus {
            override fun states(c: LauncherConfig) = HostedWidgets.states(HostedWidgets.tiles(c, wb.all(), providers))
            override fun warnings(c: LauncherConfig) = HostedWidgets.warnings(HostedWidgets.tiles(c, wb.all(), providers))
        }
        engine.activeStackMember = { _, members -> members.lastOrNull() }
        engine.poll()

        val statusBytes = src.readSidecar("", StatusJson.FILE, 65536)
        assertNotNull("status.json written", statusBytes)
        val status = Json.parseToJsonElement(String(statusBytes!!, Charsets.UTF_8)).jsonObject
        assertEquals("ok", status["result"]!!.jsonPrimitive.content)
        assertEquals("bound", status["appWidgets"]!!.jsonObject["m-weather"]!!.jsonPrimitive.content)
        assertEquals("needsApproval", status["consent"]!!.jsonObject["m-status"]!!.jsonObject["state"]!!.jsonPrimitive.content)
        val ws = status["widgetStacks"]!!.jsonObject["stack-glance"]!!.jsonObject
        assertEquals(listOf("m-weather", "m-status"), ws["members"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals("m-status", ws["active"]!!.jsonPrimitive.content)
    }

    @Test fun idUniquenessGuardsBlockCollisionsWithStackMembers() {
        val c = ok(doc(stack("$awMember,$cardMember")))
        // AddElement colliding with a member id is rejected.
        val dupAw = Json.parseToJsonElement(
            """{"id":"m-weather","type":"appWidget","requires":5,"page":"home","x":0,"y":0,"w":2,"h":1,"content":{"provider":{"package":"com.example.w","class":".W"}}}"""
        ).jsonObject
        assertFalse(Edits.apply(c, Edit.AddElement(dupAw)).applied)

        // RestoreElement for a stack whose member id is already taken returns Plan.Back.
        val collidingStack = Json.parseToJsonElement(stack(awMember, id = "stack-other", y = 0)).jsonObject
        assertEquals(ElementEdits.Plan.Back, ElementEdits.restorePlan(c, collidingStack))

        // RestoreStackMember for a member id already taken returns MemberPlan.Back.
        val dupMember = Json.parseToJsonElement(awMember).jsonObject
        assertEquals(ElementEdits.MemberPlan.Back, ElementEdits.restoreMemberPlan(c, "stack-glance", dupMember))

        // Edits.newId never returns an existing stack member id.
        var counter = 0
        val generated = Edits.newId(c, Edits.IdKind.WIDGET, "test") { counter++ }
        assertTrue(generated !in Elements.allIds(c))
    }


    // ---- Grace's S2 test-gap nits (N08, N11, N13, N14, N15) ----

    @Test fun n08AddStackWhoseMemberIdCollidesIsRejected() {
        val topAw = """{"id":"top-w","type":"appWidget","requires":5,"page":"home","x":0,"y":0,"w":2,"h":1,"content":{"provider":{"package":"com.example.w","class":".W"}}}"""
        val c = ok(doc("$topAw,${stack(awMember)}"))

        // Stack whose member ID collides with a top-level element ID is rejected.
        val collideTop = Json.parseToJsonElement(
            stack("""{"id":"top-w","type":"appWidget","content":{"provider":{"package":"com.example.w","class":".W"}}}""", id = "stack-new-1", y = 4, h = 1)
        ).jsonObject
        assertFalse("member ID colliding with top-level element must be rejected", Edits.apply(c, Edit.AddElement(collideTop)).applied)

        // Stack whose member ID collides with an existing stack's member ID is rejected.
        val collideMember = Json.parseToJsonElement(stack(awMember, id = "stack-new-2", y = 4, h = 1)).jsonObject
        assertFalse("member ID colliding with existing stack member must be rejected", Edits.apply(c, Edit.AddElement(collideMember)).applied)
    }

    @Test fun n11SkippedStackWhoseMemberProviderChangedKeepsBindingUntouched() {
        val host = FakeHost(setOf(501))
        val wb = WidgetBindings(tmp.newFolder("b_n11"), host)
        val b = WidgetBindings.Binding(501, WidgetBindings.Provider("com.example.weather", ".WeatherWidget"), "personal", WidgetBindings.State.BOUND)
        wb.put("m-weather", b)

        // Stack is skipped (requires: 9) AND member's provider changed to .OtherWidget: binding must stay untouched.
        val changedMember = """{"id":"m-weather","type":"appWidget","content":{"provider":{"package":"com.example.other","class":".OtherWidget"}}}"""
        val skippedStack = ok(doc(stack(changedMember, requires = 9)))
        wb.settle(skippedStack)
        assertEquals("skipped stack keeps binding even when provider changed", b, wb.binding("m-weather"))
        assertTrue("appWidgetId not deleted", host.deleted.isEmpty())
    }

    @Test fun n13DisabledStackOmitsHostedTilesButKeepsBindings() {
        val host = FakeHost(setOf(502))
        val wb = WidgetBindings(tmp.newFolder("b_n13"), host)
        val b = WidgetBindings.Binding(502, WidgetBindings.Provider("com.example.weather", ".WeatherWidget"), "personal", WidgetBindings.State.BOUND)
        wb.put("m-weather", b)
        val providers = HostedWidgets.Providers { _, _, _ -> HostedWidgets.Facts("Weather") }

        val disabled = ok(doc(stack("$awMember,$cardMember", extra = ""","enabled":false""")))
        wb.settle(disabled)
        assertEquals("disabled stack keeps binding", b, wb.binding("m-weather"))
        assertTrue("disabled stack emits no hosted tiles", HostedWidgets.tiles(disabled, wb.all(), providers).isEmpty())
    }

    @Test fun n14WidgetStacksStatusWithSkippedFirstMemberListsAllAndActivatesFirstShown() {
        val skippedFirst = """{"id":"m-future","type":"card","requires":9,"title":"Future","layouts":{"4x2":[{"type":"text","text":"hi"}]}}"""
        val c = ok(doc(stack("$skippedFirst,$cardMember")))
        val st = WidgetStack.status(c)["stack-glance"]!!
        assertEquals(listOf("m-future", "m-status"), st.first)
        assertEquals("m-status", st.second)
    }

    @Test fun n15DefaultActiveInConfigEngineIsFirstShownMemberWithoutOverride() = runBlocking {
        val dir = tmp.newFolder("src_n15")
        val src = LocalFileSource(dir)
        src.file.writeText(doc(stack("$awMember,$cardMember")))
        val engine = ConfigEngine(src, LastGoodStore(tmp.newFolder("lg_n15")), stabilityMs = 0, clock = { 5000L })
        // Do NOT override engine.activeStackMember: verify default is first shown member.
        engine.poll()
        val status = Json.parseToJsonElement(String(src.readSidecar("", StatusJson.FILE, 65536)!!, Charsets.UTF_8)).jsonObject
        val ws = status["widgetStacks"]!!.jsonObject["stack-glance"]!!.jsonObject
        assertEquals(listOf("m-weather", "m-status"), ws["members"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals("m-weather", ws["active"]!!.jsonPrimitive.content)
    }

    // ---- #474 S5 (WS-24, WS-25) & Grace S4 follow-up 1 (ElementInfo.name) ----

    @Test fun ws24WholeStackMoveAndResizeKeepMembersAndRecomputeMemberSizeCue() {
        val c = ok(doc(stack("$awMember,$cardMember", w = 4, h = 2), extraPages = """,{"id":"two","items":[]}"""))
        val host = FakeHost(setOf(601))
        val wb = WidgetBindings(tmp.newFolder("b_ws24"), host)
        val b = WidgetBindings.Binding(601, WidgetBindings.Provider("com.example.weather", ".WeatherWidget"), "personal", WidgetBindings.State.BOUND)
        wb.put("m-weather", b)
        val cs = ConsentStore(tmp.newFolder("c_ws24"), clock = { 6000L })
        cs.allow("m-status", Consent.lines(Elements.walk(c).first { it.id == "m-status" }.element), c)

        // Members are NOT top-level elements: ElementEdits.element returns null so members can never be moved/resized independently.
        assertNull(ElementEdits.element(c, "m-weather"))
        assertNull(ElementEdits.element(c, "m-status"))

        // Whole-stack ElementInfo bounds & pagesWithRoom work.
        val bounds = dev.nasawa.configlauncher.ui.ElementInfo.sizeBounds(c, "stack-glance")!!
        assertEquals(dev.nasawa.configlauncher.ui.ElementInfo.Limits(1, 4, 1, 5), bounds)
        assertEquals(setOf("home", "two"), dev.nasawa.configlauncher.ui.ElementInfo.pagesWithRoom(c, "stack-glance"))

        // Move whole stack to page "two": members, bindings, and consent survive intact.
        val moved = Edits.apply(c, Edit.MoveElement("stack-glance", "two", 0, 1))
        assertTrue(moved.applied)
        assertEquals(Elements.Placement("two", 0, 1, 4, 2), Elements.placement(moved.config.elements!![0]))
        assertEquals(listOf("m-weather", "m-status"), WidgetStack.memberIds(moved.config.elements!![0]))
        wb.settle(moved.config)
        cs.settle(moved.config)
        assertEquals(b, wb.binding("m-weather"))
        assertEquals(Consent.State.Allowed, cs.report(moved.config).single().state)

        // Resize whole stack to 2x1: provider min 4x2 now triggers §16.5 cue & elements[0].members[0] warning!
        val resized = Edits.apply(moved.config, Edit.ResizeElement("stack-glance", 2, 1, 0, 1))
        assertTrue(resized.applied)
        assertEquals(Elements.Placement("two", 0, 1, 2, 1), Elements.placement(resized.config.elements!![0]))
        val providers = HostedWidgets.Providers { _, _, _ -> HostedWidgets.Facts("Weather", minW = 4, minH = 2) }
        val tiles = HostedWidgets.tiles(resized.config, wb.all(), providers)
        assertEquals(1, tiles.size)
        assertNotNull("resized stack triggers §16.5 cue on member", tiles[0].range)
        val warns = HostedWidgets.warnings(tiles)
        assertEquals(1, warns.size)
        assertTrue(warns[0].startsWith("elements[0].members[0]"))
    }

    @Test fun elementInfoNameResolvesStackMemberTitleAndFallbackLabel() {
        val c = ok(doc(stack("$awMember,$cardMember")))
        assertEquals("Status", dev.nasawa.configlauncher.ui.ElementInfo.name(c, "m-status"))
        assertEquals("Weather", dev.nasawa.configlauncher.ui.ElementInfo.name(c, "m-weather", "Weather"))
        assertEquals("m-weather", dev.nasawa.configlauncher.ui.ElementInfo.name(c, "m-weather"))
    }
}
