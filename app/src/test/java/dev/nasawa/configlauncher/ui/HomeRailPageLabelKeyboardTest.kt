package dev.nasawa.configlauncher.ui

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

/** #453: on a rail with two pages, the page label is a Tab stop between `⋮` and the grid, and Shift+Tab from the first stop returns to it. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w960dp-h600dp-land-xhdpi")
class HomeRailPageLabelKeyboardTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val seed = HomeScreenSeed.rule(
        pageItems = listOf(HomeScreenSeed.app("a-a", "AppA", 0, 0, HomeScreenSeed.ABSENT), HomeScreenSeed.app("a-b", "AppB", 1, 0, HomeScreenSeed.ABSENT)),
        page2Items = listOf(HomeScreenSeed.app("a-p2", "P2App", 0, 0, HomeScreenSeed.ABSENT)), extraPages = 1,
    )
    @get:Rule val chain: RuleChain = RuleChain.outerRule(seed).around(compose)

    private fun said(n: SemanticsNode): String =
        (n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ")
            ?: n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }).orEmpty()

    private fun focused(): List<String> =
        compose.onAllNodes(SemanticsMatcher("focused") { it.config.getOrNull(SemanticsProperties.Focused) == true }).fetchSemanticsNodes().map(::said)

    private fun tab(shift: Boolean = false) {
        compose.onRoot().performKeyInput {
            if (shift) keyDown(Key.ShiftLeft)
            pressKey(Key.Tab)
            if (shift) keyUp(Key.ShiftLeft)
        }
        compose.waitForIdle()
    }

    @Test fun theRailHeadLeadsToThePageLabelThenTheGridAndBack() {
        var n = 0
        while (focused().singleOrNull() != "More options") { assertTrue("never reached More options (last was ${focused()})", n++ < 20); tab() }
        tab()
        assertEquals(listOf("Page 1, page 1 of 2"), focused())
        tab()
        assertEquals(listOf("AppA"), focused())
        tab(shift = true)
        assertEquals(listOf("Page 1, page 1 of 2"), focused())
        tab(shift = true)
        assertEquals(listOf("More options"), focused())
    }
}
