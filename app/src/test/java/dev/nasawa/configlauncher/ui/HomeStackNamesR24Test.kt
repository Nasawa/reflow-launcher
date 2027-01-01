
package dev.nasawa.configlauncher.ui

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.MainActivity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Recheck 24 group 5 (M, N): a stack member whose widget isn't installed is named by its title, or "Widget not installed",
 * never its raw id; removing a whole stack says the stack was removed.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class HomeStackNamesR24Test {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val seed = HomeScreenSeed.rule(
        pageItems = listOf(HomeScreenSeed.app("a-a", "AppA", 0, 1)),
        extraElementsFor = { name ->
            val label = if (name.contains("Titled")) """"label":"Saved Title",""" else ""
            listOf(Json.parseToJsonElement(
                """{"id":"stack-1","type":"widgetStack","requires":8,"page":"usage","x":0,"y":3,"w":4,"h":2,"members":[
                  {"id":"m-no194605","type":"appWidget","content":{$label"provider":{"package":"com.example.missing","class":".MissingWidget"}}},
                  {"id":"m-card","type":"card","requires":6,"title":"Stack Card","layouts":{"4x2":[{"type":"text","text":"Card body"}]}}]}""") as JsonObject)
        },
    )
    @get:Rule val chain: RuleChain = RuleChain.outerRule(seed).around(compose)

    private fun descriptions(): List<String> = compose.onAllNodes(androidx.compose.ui.test.SemanticsMatcher("cd") { it.config.contains(SemanticsProperties.ContentDescription) }, useUnmergedTree = true)
        .fetchSemanticsNodes().flatMap { it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }

    private fun focused(): String = compose.onAllNodes(isFocused(), useUnmergedTree = true).fetchSemanticsNodes()
        .joinToString(" | ") { if (it.config.getOrNull(SemanticsProperties.TestTag) == STACK_CONTAINER_TAG) "Widget stack, container" else it.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString().orEmpty() }

    private fun checkName(expected: String) {
        compose.waitForIdle()
        val d = descriptions().filter { "widget stack" in it }
        assertTrue("member named '" + expected + "': " + d, d.any { it.startsWith(expected + ", widget stack") })
        assertFalse("raw id never read: " + d, d.any { "m-no194605" in it })
    }

    @Test fun anUntitledNotInstalledMemberIsNamedWidgetNotInstalled() = checkName("Widget not installed")

    @Test fun aTitledNotInstalledMemberIsNamedByItsTitle() = checkName("Saved Title")

    @Test fun removingTheWholeStackSaysTheStackWasRemoved() {
        compose.waitForIdle()
        var n = 0
        while (!focused().startsWith("Widget stack, ") && n++ < 15) {
            compose.onAllNodes(isRoot()).onFirst().performKeyInput { pressKey(Key.Tab) }
            compose.waitForIdle()
        }
        assertTrue("reached the stack container: " + focused(), focused().startsWith("Widget stack, "))
        compose.onAllNodes(isRoot()).onFirst().performKeyInput { pressKey(Key.Menu) }
        compose.waitForIdle()
        compose.onNodeWithText("Remove stack").performClick()
        var frames = 0
        while (compose.onAllNodes(hasText("Removed", substring = true)).fetchSemanticsNodes().isEmpty() && frames++ < 4000) {
            compose.mainClock.advanceTimeByFrame(); org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle(); Thread.sleep(4)
        }
        val said = compose.onAllNodes(hasText("Removed", substring = true), useUnmergedTree = true).fetchSemanticsNodes()
            .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }.filter { it.startsWith("Removed") }.distinct()
        assertTrue("stack removal message: " + said, said.any { it.startsWith("Removed widget stack \"") && it.endsWith("\" from home.") })
    }
}
