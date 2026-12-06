package dev.nasawa.configlauncher.ui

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
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.MainActivity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * #461 should-fix (Grace, rail): with a title bar, Tab from `⋮` must visit the page buttons then the grid, and must
 * not loop through the dock. On a rail the head is composed after the pager, so leaving `next` to the tree is wrong;
 * `headLastStop.next` points at the first `{page}` slot, and that slot's `previous` is `headLast`.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w960dp-h600dp-land-xhdpi")
class HomeRailTitleBarKeyboardTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val bar = Json.parseToJsonElement(
        """{"id":"t-main","type":"titleBar","anchor":"top","content":{"slots":{"start":"{page}","center":"{page}","end":"{page}"}},"style":{"size":"large","color":"light"}}"""
    ) as JsonObject
    private val seed = HomeScreenSeed.rule(
        pageItems = listOf(HomeScreenSeed.app("a-a", "AppA", 0, 0, HomeScreenSeed.ABSENT), HomeScreenSeed.app("a-b", "AppB", 1, 0, HomeScreenSeed.ABSENT)),
        page2Items = listOf(HomeScreenSeed.app("a-p2", "P2App", 0, 0, HomeScreenSeed.ABSENT)), extraPages = 1,
        extraElements = listOf(bar),
    )
    @get:Rule val chain: RuleChain = RuleChain.outerRule(seed).around(compose)

    private val pageBtn = "Page 1, Pages"

    private fun said(n: SemanticsNode): String =
        (n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ")
            ?: n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }).orEmpty()

    private fun focused(): String =
        compose.onAllNodes(SemanticsMatcher("focused") { it.config.getOrNull(SemanticsProperties.Focused) == true })
            .fetchSemanticsNodes().joinToString("|") { said(it).ifEmpty { "?" } }

    private fun tab(shift: Boolean = false) {
        compose.onAllNodes(isRoot()).onFirst().performKeyInput {
            if (shift) keyDown(Key.ShiftLeft)
            pressKey(Key.Tab)
            if (shift) keyUp(Key.ShiftLeft)
        }
        compose.waitForIdle()
    }

    private fun walk(shift: Boolean, steps: Int) = List(steps) { tab(shift); focused() }

    private fun reach(name: String, shift: Boolean) {
        var n = 0
        while (focused() != name) { assertTrue("never reached $name (last was ${focused()})", n++ < 20); tab(shift) }
    }

    @Test fun tabFromTheMenuVisitsTheTitleBarPageButtonsBeforeTheGrid() {
        compose.waitForIdle()
        reach("More options", shift = false)
        val forward = walk(false, 4)
        assertEquals(listOf(pageBtn, pageBtn, pageBtn, "AppA"), forward)
        assertTrue("Tab from ⋮ must not walk into the dock", forward.none { "dock" in it.lowercase() })
    }

    @Test fun shiftTabFromTheFirstIconGoesBackThroughTheTitleBarPageButtons() {
        compose.waitForIdle()
        reach("AppA", shift = false)
        assertEquals(listOf(pageBtn, pageBtn, pageBtn, "More options"), walk(true, 4))
    }
}
