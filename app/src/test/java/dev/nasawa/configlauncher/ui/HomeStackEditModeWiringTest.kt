package dev.nasawa.configlauncher.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.ConfigLauncherApp
import dev.nasawa.configlauncher.MainActivity
import dev.nasawa.configlauncher.R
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
 * #474 S5 (§7.8), Grace's S06–S08 (#540 review): in edit mode the whole widgetStack is an [ElementDragTarget]
 * (a long-press drag draws its drop outline), its id counts as its own page's in [ElementDropPreview] (one outline,
 * not two), and tapping it selects it so [ResizeFrame] wraps the whole stack.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class HomeStackEditModeWiringTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    @get:Rule val chain: RuleChain = RuleChain.outerRule(Seed()).around(compose)
    private val app get() = ApplicationProvider.getApplicationContext<ConfigLauncherApp>()

    private class Seed : TestRule {
        override fun apply(base: Statement, d: Description) = object : Statement() {
            override fun evaluate() {
                val app = ApplicationProvider.getApplicationContext<ConfigLauncherApp>()
                app.getSharedPreferences("settings", 0).edit().clear().putBoolean("appOnly", true).putBoolean("homePromptShown", true).commit()
                val f = File(app.filesDir, "config/source/launcher.json"); f.parentFile!!.mkdirs()
                val pages = (1..2).joinToString(",") { n -> """{"id":"p$n","items":[{"id":"i$n","type":"app","package":"com.android.settings","label":"QA Settings","x":0,"y":0}]}""" }
                val stack = """{"id":"stack-1","type":"widgetStack","requires":8,"page":"p1","x":1,"y":1,"w":2,"h":2,"members":[
                    {"id":"m-card","type":"card","requires":6,"title":"Weather","source":"status.example.com",
                     "capabilities":[{"kind":"data.file"},{"kind":"ui.openUrl"}],
                     "layouts":{"2x2":[{"type":"text","text":"hi"}]}}]}"""
                f.writeText("""{"schemaVersion":1,"revision":1,"grid":{"columns":4,"rows":5},"pages":[$pages],"dock":[],"elements":[$stack]}""")
                kotlinx.coroutines.runBlocking { app.store.engine.poll(force = true) }
                base.evaluate()
            }
        }
    }

    private fun shown(text: String): Boolean { compose.waitForIdle(); return compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }
    private fun enterEdit() {
        compose.waitForIdle()
        compose.onAllNodes(hasText("QA Settings") or hasContentDescription("QA Settings", substring = true)).onFirst()
            .performTouchInput { longClick() }
        compose.onAllNodes(hasText(app.getString(R.string.action_edit_layout))).onFirst().performClick()
        assertTrue("edit mode", shown(app.getString(R.string.done)))
    }
    private fun stack(): Rect = compose.onAllNodes(hasContentDescription("widget stack", substring = true)).fetchSemanticsNodes().first().boundsInRoot
    private fun outlines(): Int = compose.onAllNodes(
        hasTestTag(ElementOutlineTags.FREE) or hasTestTag(ElementOutlineTags.TAKEN), useUnmergedTree = true,
    ).fetchSemanticsNodes().size
    private fun handles(): List<String> = compose.onAllNodes(SemanticsMatcher("handle") { n ->
        n.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("resize-") == true }, useUnmergedTree = true,
    ).fetchSemanticsNodes().map { it.config.getOrNull(SemanticsProperties.TestTag)!! }

    @Test fun s06AndS07DraggingTheWholeStackInEditModeDrawsExactlyOneDropOutline() {
        enterEdit()
        val c = stack().center
        compose.mainClock.autoAdvance = false
        compose.onRoot().performTouchInput { down(c); advanceEventTime(1_000); moveBy(Offset(0f, 60f)) }
        compose.mainClock.advanceTimeBy(200); compose.waitForIdle()
        val n = outlines()
        compose.onRoot().performTouchInput { cancel() }
        compose.mainClock.advanceTimeBy(500); compose.mainClock.autoAdvance = true
        assertEquals("the stack's own drag target draws one drop outline (and the page preview doesn't add a second)", 1, n)
    }

    @Test fun s08TappingTheStackInEditModeSelectsItAndShowsResizeHandlesAroundTheWholeStack() {
        enterEdit()
        assertTrue("nothing selected yet", handles().isEmpty())
        val s = stack()
        compose.onRoot().performTouchInput { down(s.center); up() }
        compose.waitForIdle()
        val h = handles()
        assertTrue("the selected stack gets its resize handles: $h", h.isNotEmpty())
        val hb = compose.onAllNodes(SemanticsMatcher("handle") { n ->
            n.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("resize-") == true }, useUnmergedTree = true,
        ).fetchSemanticsNodes().map { it.boundsInRoot }
        val frame = hb.reduce { a, b -> Rect(minOf(a.left, b.left), minOf(a.top, b.top), maxOf(a.right, b.right), maxOf(a.bottom, b.bottom)) }
        assertTrue("handles surround the whole stack $s vs $frame", frame.width >= s.width * 0.9f && frame.height >= s.height * 0.9f)
    }
}
