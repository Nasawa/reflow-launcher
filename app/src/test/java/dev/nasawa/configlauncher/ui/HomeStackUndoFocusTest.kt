package dev.nasawa.configlauncher.ui

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.MainActivity
import dev.nasawa.configlauncher.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * S05 (#474 Widget Stacks): after TalkBack removes a widget stack and then Undo puts it back, TalkBack focus goes to the
 * restored stack container (its `s:` stop is a fallback). The restore waits for the stack to arrive; the write runs off the
 * main thread, so the test steps its own clock.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class HomeStackUndoFocusTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val seed = HomeScreenSeed.rule(
        pageItems = listOf(HomeScreenSeed.app("a-a", "AppA", 0, 2, HomeScreenSeed.ABSENT)),
        extraElements = listOf(kotlinx.serialization.json.Json.parseToJsonElement(
            """{"id":"stack-1","type":"widgetStack","requires":8,"page":"usage","x":0,"y":3,"w":4,"h":2,"members":[
              {"id":"m-card","type":"card","requires":6,"title":"Stack Card","source":"status.example.com",
               "capabilities":[{"kind":"data.file"},{"kind":"ui.openUrl"}],
               "layouts":{"4x2":[{"type":"tile","tap":{"kind":"ui.openUrl","url":"{data:u}"},"children":[{"type":"text","text":"Open"}]}]}}
            ]}""").let { it as kotlinx.serialization.json.JsonObject }),
    )
    @get:Rule val chain: RuleChain = RuleChain.outerRule(seed).around(compose)

    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()
    private val card = "Agent usage, widget"
    private lateinit var home: android.view.View

    @Before fun talkBackOn() {
        val am = ctx.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        shadowOf(am).setEnabled(true)
        shadowOf(am).setTouchExplorationEnabled(true)
        shadowOf(am).setEnabledAccessibilityServiceList(listOf(AccessibilityServiceInfo()))
        compose.activityRule.scenario.recreate()
        compose.waitForIdle()
        home = compose.onRoot().fetchSemanticsNode().root as android.view.View
    }
    @After fun clearHook() { restoreFocusSeen = null }

    private val stackNode = SemanticsMatcher("stack") { n -> n.config.getOrNull(SemanticsProperties.ContentDescription)?.any { "widget stack" in it } == true }

    private fun talkBackFocus(): String? =
        home.accessibilityNodeProvider!!.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)?.let { (it.contentDescription ?: it.text)?.toString() }

    private fun step(until: () -> Boolean): Boolean {
        var frames = 0
        while (!until() && frames++ < 4000) { compose.mainClock.advanceTimeByFrame(); shadowOf(android.os.Looper.getMainLooper()).idle(); Thread.sleep(4) }
        return frames < 4000
    }

    @Test fun s05UndoPutsFocusBackOnTheRestoredStackContainer() {
        val seen = mutableListOf<FocusReturn>()
        restoreFocusSeen = { seen += it }
        val label = ctx.getString(R.string.action_remove_home)
        compose.mainClock.autoAdvance = false
        val node = compose.onAllNodes(SemanticsMatcher("offers remove") { n ->
            n.config.getOrNull(SemanticsActions.CustomActions)?.any { it.label == label } == true && n.config.getOrNull(SemanticsProperties.ContentDescription)?.any { "widget stack" in it } == true
        }, useUnmergedTree = true).fetchSemanticsNodes().first()
        val action = node.config.getOrNull(SemanticsActions.CustomActions)!!.first { it.label == label }
        compose.runOnUiThread { action.action() }
        assertTrue("the removed line appeared", step { compose.onAllNodesWithText(ctx.getString(R.string.merge_undo)).fetchSemanticsNodes().isNotEmpty() })
        assertTrue("the card is gone", step { compose.onAllNodes(stackNode, useUnmergedTree = true).fetchSemanticsNodes().isEmpty() })
        seen.clear()
        compose.onNodeWithText(ctx.getString(R.string.merge_undo)).performClick()
        assertTrue("the card is back", step { compose.onAllNodesWithContentDescription(card, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() })
        assertTrue("focus restore ran for the restored card", step { seen.any { it.arriving } })
        step { talkBackFocus()?.contains("widget stack") == true }
        compose.mainClock.autoAdvance = true
        val restore = seen.first { it.arriving }
        assertEquals("the restored stack's own stop is asked for first", "l:stack-1", restore.key)
        assertTrue("the stack container stop s:stack-1 is a fallback so focus lands on the stack", "s:stack-1" in restore.neighbours)
    }
}
