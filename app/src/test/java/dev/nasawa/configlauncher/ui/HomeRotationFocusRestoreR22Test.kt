package dev.nasawa.configlauncher.ui

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Recheck 22 slice 9 (ux §1.5): keyboard focus comes back to the same item after a rotation or recreate. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class HomeRotationFocusRestoreR22Test {
    private val compose = createAndroidComposeRule<dev.nasawa.configlauncher.MainActivity>()
    private val seed = HomeScreenSeed.rule(
                extraPages = 1,
        pageItems = listOf(
            HomeScreenSeed.app("a-b", "AppB", 0, 0, HomeScreenSeed.ABSENT),
            HomeScreenSeed.app("a-a", "AppA", 1, 0, HomeScreenSeed.ABSENT),
        ),
        extraElementsFor = { name ->
            if ("Stack" in name) listOf(kotlinx.serialization.json.Json.parseToJsonElement(
                """{"id":"stack-1","type":"widgetStack","requires":8,"page":"usage","x":0,"y":3,"w":2,"h":2,"members":[
                  {"id":"m-card","type":"card","requires":6,"title":"Stack Card","layouts":{"2x2":[{"type":"text","text":"Card body"}]}}]}""") as kotlinx.serialization.json.JsonObject)
            else emptyList()
        },
    )
    @get:Rule val chain: RuleChain = RuleChain.outerRule(seed).around(compose)

    private fun labels(n: SemanticsNode): List<String> =
        listOfNotNull(n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" "),
            n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }) + n.children.flatMap(::labels)

    private fun focused(): List<String> = compose.onAllNodes(
        SemanticsMatcher("input-focused") { it.config.getOrNull(SemanticsProperties.Focused) == true }, useUnmergedTree = true,
    ).fetchSemanticsNodes().map { n ->
        if (n.config.getOrNull(SemanticsProperties.TestTag) == STACK_CONTAINER_TAG) "Widget stack, container" else labels(n).firstOrNull() ?: "?"
    }

    private fun tabUntil(want: String) {
        var n = 0
        while (focused().none { want in it } && n++ < 20) {
            compose.onRoot().performKeyInput { pressKey(Key.Tab) }
            compose.waitForIdle()
        }
        assertTrue("Tab reached " + want + ", focus is " + focused(), focused().any { want in it })
    }

    private fun recreate() {
        compose.activityRule.scenario.recreate()
        compose.waitForIdle()
        repeat(GONE_WAIT_FRAMES + FOCUS_RESTORE_FRAMES + 4) { compose.waitForIdle() }
    }

    @Test fun recreateRestoresKeyboardFocusToTheSameAppIcon() {
        tabUntil("AppA")
        recreate()
        assertTrue("keyboard focus is back on AppA, not " + focused(), focused().any { "AppA" in it })
    }

    @Test fun recreateRestoresKeyboardFocusToTheSameCard() {
        tabUntil("Agent usage, widget")
        recreate()
        assertTrue("keyboard focus is back on the card, not " + focused(), focused().any { "Agent usage, widget" in it })
    }

    @Test fun recreateRestoresKeyboardFocusToTheSameWidgetStack() {
        tabUntil("Widget stack, container")
        recreate()
        assertTrue("keyboard focus is back on the stack, not " + focused(), focused().any { "Widget stack, container" in it })
    }

    @Test fun recreateAfterPlainTouchLeavesNoFocusOutline() {
        // Keyboard focus on AppA first, then the user goes back to touch. The touch must forget the keyboard stop.
        tabUntil("AppA")
        compose.onAllNodes(hasText("AppB") or hasContentDescription("AppB", substring = true)).onFirst().performTouchInput { click() }
        compose.waitForIdle()
        compose.runOnUiThread { windowTouchMode(compose.onRoot().fetchSemanticsNode().root as android.view.View, true) }
        compose.waitForIdle()
        recreate()
        compose.runOnUiThread { windowTouchMode(compose.onRoot().fetchSemanticsNode().root as android.view.View, true) }
        compose.waitForIdle()
        // Robolectric reports the window's default focus (AppB) as focused even in touch mode, before any input, so the
        // check is that the keyboard stop (AppA) is not brought back.
        assertTrue("keyboard focus on AppA is not restored after touch use, not " + focused(), focused().none { "AppA" in it })
    }

    @Test fun recreateFallsBackCleanlyWhenTheFocusedItemIsGone() {
        tabUntil("AppA")
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<dev.nasawa.configlauncher.ConfigLauncherApp>()
        val source = java.io.File(app.filesDir, "config/source/launcher.json")
        val root = kotlinx.serialization.json.Json.parseToJsonElement(source.readText()) as kotlinx.serialization.json.JsonObject
        val pages = root["pages"] as kotlinx.serialization.json.JsonArray
        val p0 = pages[0] as kotlinx.serialization.json.JsonObject
        val items = (p0["items"] as kotlinx.serialization.json.JsonArray).filter { (it as kotlinx.serialization.json.JsonObject)["id"].toString() != "\"a-a\"" }
        source.writeText(kotlinx.serialization.json.JsonObject(root + ("pages" to kotlinx.serialization.json.JsonArray(listOf(kotlinx.serialization.json.JsonObject(p0 + ("items" to kotlinx.serialization.json.JsonArray(items)))) + pages.drop(1)))).toString())
        kotlinx.coroutines.runBlocking { app.store.engine.poll(force = true) }
        recreate()
        assertTrue("AppA is gone", compose.onAllNodes(hasText("AppA")).fetchSemanticsNodes().isEmpty())
        assertTrue("focus falls back to the first grid stop, AppB, not " + focused(), focused() == listOf("AppB"))
        assertTrue("at most one focused stop, not " + focused(), focused().size <= 1)
    }

    @Test fun recreateRestoresKeyboardFocusToTopBarApps() {
        tabUntil("Apps")
        assertEquals(listOf("Apps"), focused())
        recreate()
        assertEquals("keyboard focus is back on Apps, not " + focused(), listOf("Apps"), focused())
    }

    @Test fun recreateRestoresKeyboardFocusToThePageLabel() {
        tabUntil("page 1 of 2")
        recreate()
        assertTrue("keyboard focus is back on the page label, not " + focused(), focused().any { "page 1 of 2" in it })
    }

    /** Grace #567 B2: a touch while the restore waits for a removed item cancels it; no keyboard focus is forced back. */
    @Test fun aTouchDuringTheRestoreWaitCancelsTheRestore() {
        tabUntil("AppA")
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<dev.nasawa.configlauncher.ConfigLauncherApp>()
        val source = java.io.File(app.filesDir, "config/source/launcher.json")
        val root = kotlinx.serialization.json.Json.parseToJsonElement(source.readText()) as kotlinx.serialization.json.JsonObject
        val pages = root["pages"] as kotlinx.serialization.json.JsonArray
        val p0 = pages[0] as kotlinx.serialization.json.JsonObject
        val items = (p0["items"] as kotlinx.serialization.json.JsonArray).filter { (it as kotlinx.serialization.json.JsonObject)["id"].toString() != "\"a-a\"" }
        source.writeText(kotlinx.serialization.json.JsonObject(root + ("pages" to kotlinx.serialization.json.JsonArray(listOf(kotlinx.serialization.json.JsonObject(p0 + ("items" to kotlinx.serialization.json.JsonArray(items)))) + pages.drop(1)))).toString())
        kotlinx.coroutines.runBlocking { app.store.engine.poll(force = true) }
        compose.mainClock.autoAdvance = false
        compose.activityRule.scenario.recreate()
        repeat(5) { compose.mainClock.advanceTimeByFrame(); org.robolectric.shadows.ShadowLooper.idleMainLooper() }
        compose.onRoot().performTouchInput { click(androidx.compose.ui.geometry.Offset(5f, 700f)) }
        compose.runOnUiThread { windowTouchMode(compose.onRoot().fetchSemanticsNode().root as android.view.View, true) }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        repeat(GONE_WAIT_FRAMES + FOCUS_RESTORE_FRAMES + 4) { compose.waitForIdle() }
        val touch = (compose.onRoot().fetchSemanticsNode().root as android.view.View).isInTouchMode
        assertTrue("the touch is not overridden by keyboard mode", touch)
    }

    private fun removeAppA() {
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<dev.nasawa.configlauncher.ConfigLauncherApp>()
        val source = java.io.File(app.filesDir, "config/source/launcher.json")
        val root = kotlinx.serialization.json.Json.parseToJsonElement(source.readText()) as kotlinx.serialization.json.JsonObject
        val pages = root["pages"] as kotlinx.serialization.json.JsonArray
        val p0 = pages[0] as kotlinx.serialization.json.JsonObject
        val items = (p0["items"] as kotlinx.serialization.json.JsonArray).filter { (it as kotlinx.serialization.json.JsonObject)["id"].toString() != "\"a-a\"" }
        source.writeText(kotlinx.serialization.json.JsonObject(root + ("pages" to kotlinx.serialization.json.JsonArray(listOf(kotlinx.serialization.json.JsonObject(p0 + ("items" to kotlinx.serialization.json.JsonArray(items)))) + pages.drop(1)))).toString())
        kotlinx.coroutines.runBlocking { app.store.engine.poll(force = true) }
    }

    /** Grace #567 B4: Tab pressed during the gone-item wait cancels the restore and its fallback. */
    @Test fun tabDuringTheRestoreWaitCancelsTheRestore() {
        tabUntil("AppA")
        removeAppA()
        compose.mainClock.autoAdvance = false
        compose.activityRule.scenario.recreate()
        repeat(5) { compose.mainClock.advanceTimeByFrame(); org.robolectric.shadows.ShadowLooper.idleMainLooper() }
        compose.onRoot().performKeyInput { pressKey(Key.Tab) }
        repeat(2) { compose.mainClock.advanceTimeByFrame(); org.robolectric.shadows.ShadowLooper.idleMainLooper() }
        compose.onRoot().performKeyInput { pressKey(Key.Tab) }
        repeat(2) { compose.mainClock.advanceTimeByFrame(); org.robolectric.shadows.ShadowLooper.idleMainLooper() }
        val afterTabs = focused()
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        repeat(GONE_WAIT_FRAMES + FOCUS_RESTORE_FRAMES + 4) { compose.waitForIdle() }
        assertTrue("the user's Tab is not overridden by the fallback: after tabs " + afterTabs + ", later " + focused(), focused() == afterTabs)
    }

    /** Grace #567 B1b: More options has its own key, so rotation brings focus back to it, not to Apps. */
    @Test fun recreateRestoresKeyboardFocusToMoreOptions() {
        tabUntil("More options")
        assertEquals(listOf("More options"), focused())
        recreate()
        assertEquals("keyboard focus is back on More options, not " + focused(), listOf("More options"), focused())
    }

    private fun touchModeNow() = (compose.onRoot().fetchSemanticsNode().root as android.view.View).isInTouchMode

    /** Grace #567 B2a: a finger-down during the gone-item wait cancels the restore, even if the window stays out of touch mode. */
    @Test fun aFingerDownDuringTheRestoreWaitCancelsTheRestoreWithoutTouchMode() {
        tabUntil("AppA")
        removeAppA()
        compose.mainClock.autoAdvance = false
        compose.activityRule.scenario.recreate()
        repeat(5) { compose.mainClock.advanceTimeByFrame(); org.robolectric.shadows.ShadowLooper.idleMainLooper() }
        compose.onRoot().performTouchInput { click(androidx.compose.ui.geometry.Offset(5f, 700f)) }
        compose.runOnUiThread { windowTouchMode(compose.onRoot().fetchSemanticsNode().root as android.view.View, false) }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        repeat(GONE_WAIT_FRAMES + FOCUS_RESTORE_FRAMES + 4) { compose.waitForIdle() }
        assertTrue("the finger-down is not overridden by the fallback, focus is " + focused(), focused() != listOf("AppB"))
    }

    /** Grace #567 B2b: the window entering touch mode during the gone-item wait cancels the restore, with no finger-down counted. */
    @Test fun enteringTouchModeDuringTheRestoreWaitCancelsTheRestore() {
        tabUntil("AppA")
        removeAppA()
        compose.mainClock.autoAdvance = false
        compose.activityRule.scenario.recreate()
        repeat(5) { compose.mainClock.advanceTimeByFrame(); org.robolectric.shadows.ShadowLooper.idleMainLooper() }
        compose.runOnUiThread { windowTouchMode(compose.onRoot().fetchSemanticsNode().root as android.view.View, true) }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        repeat(GONE_WAIT_FRAMES + FOCUS_RESTORE_FRAMES + 4) { compose.waitForIdle() }
        compose.runOnUiThread { windowTouchMode(compose.onRoot().fetchSemanticsNode().root as android.view.View, true) }
        compose.waitForIdle()
        assertTrue("touch mode is not overridden by keyboard mode", touchModeNow())
        assertTrue("the fallback does not move focus to AppB, focus is " + focused(), focused() != listOf("AppB"))
    }

    /** 441/486: rotating back after the first rotation keeps keyboard focus on the same stop. */
    @Test fun twoRecreatesInARowKeepKeyboardFocusOnTheSameAppIcon() {
        tabUntil("AppA")
        recreate()
        assertTrue("first recreate restores AppA, not " + focused(), focused().any { "AppA" in it })
        recreate()
        assertTrue("second recreate restores AppA, not " + focused(), focused().any { "AppA" in it })
    }

    /** 486: Apps reached by the very first Tab is restored after a recreate. */
    @Test fun recreateRestoresTheStopReachedByTheVeryFirstTab() {
        compose.onRoot().performKeyInput { pressKey(Key.Tab) }
        compose.waitForIdle()
        val first = focused()
        recreate()
        assertEquals("the stop reached by the very first Tab is restored, was " + first, first, focused())
    }

    private fun savedStop() = androidx.lifecycle.ViewModelProvider(compose.activity)[HomeViewModel::class.java].rotationFocusKey

    /** Grace #569 G8: entering touch mode without a touch on home keeps the remembered rotation stop; a touch forgets it. */
    @Test fun onlyATouchForgetsTheRememberedRotationStop() {
        tabUntil("AppA")
        assertEquals("i:a-a", savedStop())
        compose.runOnUiThread { windowTouchMode(compose.onRoot().fetchSemanticsNode().root as android.view.View, true) }
        compose.waitForIdle()
        assertEquals("touch mode without a touch keeps the stop", "i:a-a", savedStop())
        compose.runOnUiThread { windowTouchMode(compose.onRoot().fetchSemanticsNode().root as android.view.View, false) }
        compose.waitForIdle()
        compose.onRoot().performTouchInput { click(androidx.compose.ui.geometry.Offset(5f, 700f)) }
        compose.waitForIdle()
        assertEquals("a touch forgets the stop", "", savedStop())
    }
}
