package dev.nasawa.configlauncher.ui

import android.view.View
import android.view.ViewGroup
import android.widget.Button
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.ConfigLauncherApp
import dev.nasawa.configlauncher.MainActivity
import dev.nasawa.configlauncher.hosted.LongPressHostView
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * #517: two hosted widgets on the page, keyboard focus on a control inside one of them; a launcher.json write (an agent's
 * layout write) replaces both widgets. No crash ("LayoutNode should be attached to an owner"), and focus is not left in a
 * widget that left.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class HomeHostedLayoutWrite517Test {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val seed = HomeScreenSeed.rule(
        pageItems = listOf(HomeScreenSeed.app("a-a", "AppA", 0, 0, HomeScreenSeed.ABSENT)),
        hostedProvider = true, boundWidget = "w-gal" to 7, moreBound = listOf("w-two" to 8),
        extraElements = listOf(HomeScreenSeed.widget("w-gal", 0, 1, 2, 1), HomeScreenSeed.widget("w-two", 0, 2, 2, 1)),
    )
    @get:Rule val chain: RuleChain = RuleChain.outerRule(seed).around(compose)

    private val app get() = ApplicationProvider.getApplicationContext<ConfigLauncherApp>()

    private fun said(n: SemanticsNode): String =
        (n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ")
            ?: n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }).orEmpty()

    private fun hosts(): List<LongPressHostView> {
        fun find(v: View): List<LongPressHostView> =
            if (v is LongPressHostView) listOf(v) else (v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { find(g.getChildAt(it)) } }.orEmpty()
        return find(compose.activity.window.decorView).sortedBy { h -> IntArray(2).also(h::getLocationOnScreen)[1] }
    }

    private fun focused(): String {
        hosts().firstNotNullOfOrNull { it.findFocus() as? Button }?.let { return it.text.toString() }
        if (hosts().any { it.isFocused }) return "HOST"
        return compose.onAllNodes(SemanticsMatcher("focused") { it.config.getOrNull(SemanticsProperties.Focused) == true })
            .fetchSemanticsNodes().joinToString("|") { said(it) }
    }

    private fun frame() {
        compose.mainClock.advanceTimeByFrame()
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
    }

    private fun addControls() {
        compose.waitForIdle()
        val hs = hosts()
        assertEquals("both widgets are bound and on screen", 2, hs.size)
        hs.forEachIndexed { i, h -> for (t in 1..3) h.addView(Button(compose.activity).apply { text = "BC"[i].toString() + t; isFocusable = true; id = 2000 + 10 * i + t }) }
        compose.waitForIdle()
    }

    private fun tab() { compose.onAllNodes(isRoot()).onFirst().performKeyInput { pressKey(Key.Tab) }; compose.waitForIdle() }
    private fun reach(control: String) { var n = 0; while (focused() != control) { assertTrue("never reached " + control + " (" + focused() + ")", n++ < 30); tab() } }

    private fun src() = java.io.File(app.filesDir, "config/source/launcher.json")

    /** An agent's layout write: both hosted widgets are replaced by new elements (new ids) in the same cells. */
    private fun replaceBothWidgets() {
        val json = Json.parseToJsonElement(src().readText()) as JsonObject
        val els = (json["elements"] as JsonArray).map { e ->
            val o = e as JsonObject
            val id = (o["id"] as JsonPrimitive).content
            if (id == "w-gal" || id == "w-two") JsonObject(o + ("id" to JsonPrimitive(id + "-new"))) else o
        }
        src().writeText(JsonObject(json + ("elements" to JsonArray(els))).toString())
        kotlinx.coroutines.runBlocking { app.store.engine.flush() }
        val loaded = kotlinx.coroutines.runBlocking { app.store.engine.poll(force = true) }
        assertTrue("the rewritten file was loaded", loaded)
    }

    private fun replaceWithFocusOn(control: String) {
        addControls()
        reach(control)
        compose.mainClock.autoAdvance = false
        replaceBothWidgets()
        repeat(GONE_WAIT_FRAMES + FOCUS_RESTORE_FRAMES + 30) { frame() }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        val left = hosts().flatMap { h -> (0 until h.childCount).mapNotNull { (h.getChildAt(it) as? Button)?.text?.toString() } }
        assertTrue("the old widgets' controls are gone (" + left + ")", left.none { it.startsWith("B") || it.startsWith("C") })
        val f = focused()
        assertTrue("focus is not left in a widget that left (was " + f + ")", !f.startsWith("B") && !f.startsWith("C"))
    }

    @Test fun aLayoutWriteReplacingBothWidgetsWithFocusOnTheFirstsControlDoesNotCrash() = replaceWithFocusOn("B2")

    @Test fun aLayoutWriteReplacingBothWidgetsWithFocusOnTheSecondsControlDoesNotCrash() = replaceWithFocusOn("C2")
}
