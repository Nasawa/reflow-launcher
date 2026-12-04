package dev.nasawa.configlauncher.ui

import android.os.Bundle
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.apps.InstalledApps
import dev.nasawa.configlauncher.card.CardFixtures
import dev.nasawa.configlauncher.config.ConfigCodec
import dev.nasawa.configlauncher.config.Elements
import dev.nasawa.configlauncher.config.ParseResult
import dev.nasawa.configlauncher.consent.ConsentUi
import dev.nasawa.configlauncher.model.AppItem
import dev.nasawa.configlauncher.model.FolderItem
import dev.nasawa.configlauncher.model.Grid
import dev.nasawa.configlauncher.model.InstalledApp
import dev.nasawa.configlauncher.model.ResolvedItem
import dev.nasawa.configlauncher.model.ResolvedPage
import dev.nasawa.configlauncher.store.ConfigEngine
import dev.nasawa.configlauncher.store.LastGoodStore
import dev.nasawa.configlauncher.store.LocalFileSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File

/**
 * #429: TalkBack order on home follows the grid row-major (reading start of each row first), each card's content stays
 * right after its own card stop, and the dock is last. The order is read from the "traversal before" links Compose puts on
 * the accessibility nodes, which is what TalkBack follows. The chrome around the grid is laid out as HomeScreen does it:
 * top bar (traversal group 0), pager (traversal group 1), bottom dock (traversal group 2). Robolectric, fake clock
 * (CardFixtures.NOW).
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class HomeTraversalOrderTest {
    @get:Rule val rule = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()
    private val ctx get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val settings = InstalledApp("com.android.settings", "com.android.settings.Settings", "Settings")

    private val beforeKey = "android.view.accessibility.extra.EXTRA_DATA_TEST_TRAVERSALBEFORE_VAL"

    private fun app(label: String, x: Int, y: Int) = ResolvedItem(AppItem("a-$label", settings.packageName, x = x, y = y, label = label), settings)
    private fun folder(label: String, x: Int, y: Int) = ResolvedItem(FolderItem("f-$label", label, emptyList(), x, y), null)

    private fun host(configJson: String): CardHost {
        val engine = ConfigEngine(LocalFileSource(tmp.newFolder()), LastGoodStore(tmp.newFolder()), 0)
        return CardHost(ctx, CoroutineScope(Dispatchers.Unconfined), engine, null, minReloadMs = 0, featureLevel = 7).also {
            it.config = (ConfigCodec.decode(configJson, featureLevel = Elements.FL_FETCH) as ParseResult.Ok).config
            it.now = CardFixtures.NOW
        }
    }

    /** The `card-usage` fixture: one live card `w-usage` ("Agent usage") whose content region reads its metrics. */
    private val usageConfig: String by lazy { File(System.getProperty("repoRoot"), "test-fixtures/configs/valid/card-usage.json").readText() }

    private fun enableAccessibility() {
        val am = ctx.getSystemService(android.content.Context.ACCESSIBILITY_SERVICE) as android.view.accessibility.AccessibilityManager
        Shadows.shadowOf(am).setEnabled(true)
        Shadows.shadowOf(am).setTouchExplorationEnabled(true)
        Shadows.shadowOf(am).setEnabledAccessibilityServiceList(listOf(android.accessibilityservice.AccessibilityServiceInfo()))
    }

    @Composable
    private fun HomeLike(dir: LayoutDirection, dock: List<ResolvedItem>, grid: @Composable () -> Unit) {
        MaterialTheme {
            CompositionLocalProvider(LocalLayoutDirection provides dir) {
                val apps = InstalledApps(ctx)
                val drag = DragController({ error("unused") }) {}
                Column(Modifier.size(400.dp, 800.dp)) {
                    Box(Modifier.homeTraversalGroup(HOME_TOP_BAR_TRAVERSAL)) { Text("Top bar") }
                    Box(Modifier.weight(1f).fillMaxSize().homeTraversalGroup(HOME_PAGER_TRAVERSAL)) { grid() }
                    Box(Modifier.homeTraversalGroup(HOME_DOCK_TRAVERSAL)) {
                        BottomDock(dock, apps, drag, {}, {}, { _, _ -> emptyList() })
                    }
                }
            }
        }
    }

    /**
     * TalkBack swipe order: the screen-reader stops chained by their "traversal before" links (each stop names the one read
     * after it), each named by its own label or, for a merged tile, the labels under it.
     */
    private fun swipeOrder(): List<String> {
        val v = rule.onRoot().fetchSemanticsNode().root as View
        val provider = v.accessibilityNodeProvider!!
        // The accessibility provider's child walk is empty under Robolectric, so a merged tile's label is read from the
        // semantics tree: the stop's own label, then the labels of the semantics nodes under it, top to bottom.
        val sem = rule.onAllNodes(androidx.compose.ui.test.SemanticsMatcher("all") { true }, useUnmergedTree = true).fetchSemanticsNodes().associateBy { it.id }
        fun labelsUnder(n: androidx.compose.ui.semantics.SemanticsNode): List<String> {
            val own = (n.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.ContentDescription)?.joinToString(" ")
                ?: n.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Text)?.joinToString(" ")).orEmpty()
            val kids = n.children.sortedWith(compareBy({ it.boundsInRoot.top }, { it.boundsInRoot.left })).flatMap { labelsUnder(it) }
            return (if (own.isNotEmpty()) listOf(own) else emptyList()) + kids
        }
        fun said(id: Int): String = sem[id]?.let { labelsUnder(it).distinct().joinToString(" ") }.orEmpty()
        val next = mutableMapOf<Int, Int>()
        val hasPrev = mutableSetOf<Int>()
        // Collect ids from the tree. A fixed cap (the old MAX_ID = 400) misses stops once Compose's
        // process-global semantics-id counter has moved on (e.g. after AddPageTest, ids are in the 900s).
        val ids = (
            rule.onAllNodes(SemanticsMatcher("all") { true }, useUnmergedTree = true).fetchSemanticsNodes() +
                rule.onAllNodes(SemanticsMatcher("all") { true }, useUnmergedTree = false).fetchSemanticsNodes()
            ).map { it.id }.toSet()
        for (id in ids) {
            val info = provider.createAccessibilityNodeInfo(id) ?: continue
            val args = Bundle().apply { putString("android.view.accessibility.extra.EXTRA_DATA_REQUESTED", beforeKey) }
            provider.addExtraDataToAccessibilityNodeInfo(id, info, beforeKey, args)
            val n = info.extras.getInt(beforeKey, -1)
            if (n >= 0) { next[id] = n; hasPrev += n }
        }
        val start = next.keys.single { it !in hasPrev }
        val order = mutableListOf<String>()
        val seen = mutableSetOf<Int>()
        var cur: Int? = start
        while (cur != null && seen.add(cur)) {
            order += said(cur)
            cur = next[cur]
        }
        return order
    }

    /** The stops in [order] that contain one of [marks], as that mark (so a merged tile or card content reads as one word). */
    private fun List<String>.marked(vararg marks: String): List<String> = mapNotNull { s -> marks.firstOrNull { s == it || Regex("\\b" + Regex.escape(it) + "\\b").containsMatchIn(s) } }

    private fun gridPage(items: List<ResolvedItem>, live: List<ConsentUi.Live>, cards: CardHost?): @Composable () -> Unit = {
        val apps = InstalledApps(ctx)
        val drag = DragController({ error("unused") }) {}
        PageGrid(ResolvedPage("p0", "Home", items), Grid(columns = 4, rows = 5), apps, drag, false, {}, {}, { _, _ -> emptyList() }, {},
            live = live, cards = cards)
    }

    private fun live(id: String, x: Int, y: Int, w: Int = 2, h: Int = 2) = ConsentUi.Live(id, Elements.Placement("p0", x, y, w, h), null)

    private fun show(dir: LayoutDirection, items: List<ResolvedItem>, live: List<ConsentUi.Live>) {
        enableAccessibility()
        val cards = host(usageConfig)
        rule.setContent { HomeLike(dir, listOf(app("DockApp", 0, 0)), gridPage(items, live, cards)) }
        rule.waitForIdle()
    }

    // "Context" is only in the card's content region, so it stands for that stop.
    private val marks = arrayOf("Top bar", "Folder", "Context", "Agent usage, widget", "AppA", "AppB", "AppC", "DockApp")

    @Test fun pageWithAFolderAndACardReadsFolderThenCardContentThenDock() {
        // Claw's page 1: a folder at the row start and a card beside it. The card's content was read after the dock.
        show(LayoutDirection.Ltr, listOf(folder("Folder", 0, 0)), listOf(live("w-usage", 2, 0)))
        assertEquals(listOf("Top bar", "Folder", "Agent usage, widget", "Context", "DockApp"), swipeOrder().marked(*marks))
    }

    @Test fun pageWithIconsAboveAndBelowACardReadsItInRowOrder() {
        // Claw's page 2: app icons and a card. The card was read after every icon.
        show(LayoutDirection.Ltr, listOf(app("AppA", 0, 0), app("AppB", 1, 0), app("AppC", 0, 3)), listOf(live("w-usage", 0, 1)))
        assertEquals(listOf("Top bar", "AppA", "AppB", "Agent usage, widget", "Context", "AppC", "DockApp"), swipeOrder().marked(*marks))
    }

    @Test fun aCardAtTheRowStartComesBeforeAnIconLaterInTheSameRow() {
        show(LayoutDirection.Ltr, listOf(app("AppA", 3, 0)), listOf(live("w-usage", 0, 0)))
        assertEquals(listOf("Top bar", "Agent usage, widget", "Context", "AppA", "DockApp"), swipeOrder().marked(*marks))
    }

    @Test fun rtlReadsEachRowFromColumnZeroOnTheRight() {
        // Column 0 is on the right in RTL, so it is still the row start.
        show(LayoutDirection.Rtl, listOf(app("AppA", 3, 0), folder("Folder", 0, 1)), listOf(live("w-usage", 0, 0)))
        assertEquals(listOf("Top bar", "Agent usage, widget", "Context", "AppA", "Folder", "DockApp"), swipeOrder().marked(*marks))
    }

    @Test fun gridTraversalIndexIsRowMajorFromTheRowStart() {
        assertEquals(0f, gridTraversalIndex(0, 0, 4))
        assertEquals(3f, gridTraversalIndex(3, 0, 4))
        assertEquals(4f, gridTraversalIndex(0, 1, 4))
        assertEquals(19f, gridTraversalIndex(3, 4, 4))
    }


    @Test fun productionChromeKeepsThePagerAGroupAndTheDockAtTwo() {
        // HomeLike used to rebuild the chrome, so a dock index of 0.5 or a pager that lost isTraversalGroup
        // would not have failed these tests. This assertion is on the production modifiers/helpers HomeScreen uses.
        rule.setContent {
            MaterialTheme {
                Column(Modifier.size(400.dp, 800.dp)) {
                    Box(Modifier.homeTraversalGroup(HOME_TOP_BAR_TRAVERSAL)) { Text("Top bar") }
                    Box(Modifier.weight(1f).fillMaxSize().homeTraversalGroup(HOME_PAGER_TRAVERSAL)) { Text("Pager") }
                    Box(Modifier.homeTraversalGroup(HOME_DOCK_TRAVERSAL)) { Text("Dock") }
                }
            }
        }
        rule.waitForIdle()
        fun groupOf(label: String): androidx.compose.ui.semantics.SemanticsNode {
            val n = rule.onNodeWithText(label, useUnmergedTree = true).fetchSemanticsNode()
            var cur: androidx.compose.ui.semantics.SemanticsNode? = n
            while (cur != null) {
                if (cur.config.getOrNull(SemanticsProperties.IsTraversalGroup) == true) return cur
                cur = cur.parent
            }
            error("no traversal group above $label")
        }
        val pager = groupOf("Pager")
        val dock = groupOf("Dock")
        val pagerIndex = pager.config.getOrNull(SemanticsProperties.TraversalIndex) ?: 0f
        val dockIndex = dock.config.getOrNull(SemanticsProperties.TraversalIndex) ?: 0f
        assertEquals("pager stays a traversal group at 1 (removing isTraversalGroup fails this)", HOME_PAGER_TRAVERSAL, pagerIndex)
        assertTrue("pager is a traversal group", pager.config.getOrNull(SemanticsProperties.IsTraversalGroup) == true)
        assertEquals("dock stays at 2 (moving it to 0.5 fails this)", HOME_DOCK_TRAVERSAL, dockIndex)
        assertTrue("dock is a traversal group after the pager", dockIndex > pagerIndex)
    }

    @Test fun swipeOrderStillFindsStopsWhenSemanticsIdsAreWellAboveTheOldCap() {
        // The CI failure: after AddPageTest, Compose ids were 973–1042 and a 0..400 scan found nothing.
        // Pads are hidden from TalkBack so they only consume ids; the home is composed in the same setContent
        // (the test rule does not allow a second setContent).
        enableAccessibility()
        val cards = host(usageConfig)
        val items = listOf(folder("Folder", 0, 0))
        val live = listOf(live("w-usage", 2, 0))
        rule.setContent {
            MaterialTheme {
                Column {
                    Box(Modifier.clearAndSetSemantics { }) {
                        repeat(500) { Text("pad-$it") }
                    }
                    HomeLike(LayoutDirection.Ltr, listOf(app("DockApp", 0, 0)), gridPage(items, live, cards))
                }
            }
        }
        rule.waitForIdle()
        val ids = rule.onAllNodes(SemanticsMatcher("all") { true }, useUnmergedTree = true).fetchSemanticsNodes().map { it.id }
        assertTrue("padding nodes should push ids above the old 400 cap, was ${ids.maxOrNull()}", (ids.maxOrNull() ?: 0) > 400)
        assertEquals(listOf("Top bar", "Folder", "Agent usage, widget", "Context", "DockApp"), swipeOrder().marked(*marks))
    }
}
