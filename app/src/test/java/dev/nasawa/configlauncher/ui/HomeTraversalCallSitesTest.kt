package dev.nasawa.configlauncher.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.SemanticsMatcher
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.ConfigLauncherApp
import dev.nasawa.configlauncher.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.junit.runners.model.Statement
import org.robolectric.annotation.Config
import java.io.File

/**
 * #432 nit: HomeLike / helper-only chrome wouldn't catch a dock call site at 0.5 or a pager that
 * dropped [homeTraversalGroup]. These compose the real HomeScreen (and so DockRail) call sites.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class HomeTraversalCallSitesTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    @get:Rule val chain: RuleChain = RuleChain.outerRule(Seed()).around(compose)

    private class Seed : TestRule {
        override fun apply(base: Statement, d: Description) = object : Statement() {
            override fun evaluate() {
                val app = ApplicationProvider.getApplicationContext<ConfigLauncherApp>()
                app.getSharedPreferences("settings", 0).edit().putBoolean("appOnly", true).putBoolean("homePromptShown", true).commit()
                val f = File(app.filesDir, "config/source/launcher.json"); f.parentFile!!.mkdirs()
                f.writeText(javaClass.getResource("/pager/pages3.json")!!.readText())
                kotlinx.coroutines.runBlocking { app.store.engine.poll(force = true) }
                base.evaluate()
            }
        }
    }

    private fun allNodes(): List<SemanticsNode> =
        compose.onAllNodes(SemanticsMatcher("all") { true }, useUnmergedTree = true).fetchSemanticsNodes()

    /** The HorizontalPager node itself (custom actions), not an ancestor group. */
    private fun pagerNode(): SemanticsNode = allNodes().first { n ->
        n.config.getOrNull(SemanticsActions.CustomActions)?.any { it.label == "Open app list" } == true
    }

    private fun closestGroup(n: SemanticsNode): SemanticsNode {
        var cur: SemanticsNode? = n
        while (cur != null) {
            if (cur.config.getOrNull(SemanticsProperties.IsTraversalGroup) == true) return cur
            cur = cur.parent
        }
        error("no traversal group above node ${n.id}")
    }

    private fun assertPagerIsGroupAtOne(pager: SemanticsNode) {
        // Assert on the pager node itself so dropping .homeTraversalGroup(HOME_PAGER_TRAVERSAL)
        // there fails even if an ancestor is still a group at 1.
        assertTrue("HorizontalPager itself is a traversal group (dropping the helper fails this)",
            pager.config.getOrNull(SemanticsProperties.IsTraversalGroup) == true)
        assertEquals("HorizontalPager stays at 1 (dropping the helper fails this)",
            1f, pager.config.getOrNull(SemanticsProperties.TraversalIndex) ?: 0f)
    }

    private fun assertDockGroupAtTwo(dockGroup: SemanticsNode, pagerIndex: Float) {
        val dockIndex = dockGroup.config.getOrNull(SemanticsProperties.TraversalIndex) ?: 0f
        assertTrue("dock is a traversal group", dockGroup.config.getOrNull(SemanticsProperties.IsTraversalGroup) == true)
        assertEquals("dock call site stays at 2 (homeTraversalGroup(0.5f) fails this)", 2f, dockIndex)
        assertTrue("dock is after the pager", dockIndex > pagerIndex)
    }

    @Test @Config(qualifiers = "w411dp-h891dp-port-xhdpi")
    fun compactHomeScreenKeepsThePagerAGroupAndTheDockAtTwo() {
        compose.waitForIdle()
        assertTrue("compact layout has no dock rail", compose.onAllNodes(hasTestTag("dockRail")).fetchSemanticsNodes().isEmpty())
        val pager = pagerNode()
        assertPagerIsGroupAtOne(pager)
        // The bottom dock wraps BottomDock with homeTraversalGroup(2). Dock tiles speak "<label>, dock".
        val dockTiles = compose.onAllNodes(hasContentDescription(", dock", substring = true), useUnmergedTree = true)
            .fetchSemanticsNodes()
        assertTrue("compact HomeScreen draws a dock tile", dockTiles.isNotEmpty())
        assertDockGroupAtTwo(closestGroup(dockTiles.first()), pager.config.getOrNull(SemanticsProperties.TraversalIndex) ?: 0f)
    }

    @Test @Config(qualifiers = "w960dp-h600dp-land-xhdpi")
    fun railHomeScreenKeepsThePagerAGroupAndTheDockAtTwo() {
        compose.waitForIdle()
        val railNodes = compose.onAllNodes(hasTestTag("dockRail"), useUnmergedTree = true).fetchSemanticsNodes()
        assertTrue("rail layout composes DockRail", railNodes.isNotEmpty())
        val pager = pagerNode()
        assertPagerIsGroupAtOne(pager)
        // DockRail's items column is the dock group at 2. Walk up from a dock tile inside the rail.
        val rail = railNodes.first()
        val dockTiles = compose.onAllNodes(hasContentDescription(", dock", substring = true), useUnmergedTree = true)
            .fetchSemanticsNodes()
        assertTrue("DockRail draws a dock tile", dockTiles.isNotEmpty())
        assertDockGroupAtTwo(closestGroup(dockTiles.first()), pager.config.getOrNull(SemanticsProperties.TraversalIndex) ?: 0f)
        // The rail path also wraps HomeBody with homeTraversalGroup(1). That node is a proper
        // ancestor of the HorizontalPager and a sibling of DockRail; dropping the helper there
        // must fail even though the pager itself is still a group at 1.
        val railParent = rail.parent ?: error("dockRail has no parent")
        var body: SemanticsNode? = pager.parent
        while (body != null && body.parent?.id != railParent.id) body = body.parent
        assertTrue("HomeBody next to DockRail is in the tree (dropping the helper removes this node)",
            body != null && body.id != pager.id)
        assertTrue("HomeBody next to DockRail is a traversal group at 1 (dropping the helper fails this)",
            body!!.config.getOrNull(SemanticsProperties.IsTraversalGroup) == true)
        assertEquals(1f, body.config.getOrNull(SemanticsProperties.TraversalIndex) ?: 0f)
    }
}
