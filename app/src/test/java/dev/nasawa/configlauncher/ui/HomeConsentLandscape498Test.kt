package dev.nasawa.configlauncher.ui

import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * #498 (Recheck 11): on the A51 in landscape (914 x 340 dp, 420 dpi), 2x1 and 3x1 consent tiles drew only the shield and sat narrower
 * than their cells.
 *  - 2x1 shows `[shield] Needs your OK`, 3x1 shows `title · reason`, each on one line (the row; the cells are about 48 dp tall).
 *  - A consent tile fills its cells (its 2 dp frame padding is inside that): the §17.8 k <= 1.5 cap that centred a card in its
 *    span (and cut a 2x1 to 240 dp) does not apply to a tile that draws no card.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w914dp-h340dp-land-420dpi")
class HomeConsentLandscape498Test {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val seed = HomeScreenSeed.rule(
        pageItems = listOf(
            HomeScreenSeed.app("a-a", "AppA", 0, 0, HomeScreenSeed.ABSENT),
            HomeScreenSeed.app("a-b", "AppB", 1, 0, HomeScreenSeed.ABSENT),
            HomeScreenSeed.app("a-c", "AppC", 0, 1, HomeScreenSeed.ABSENT),
        ),
        extraElements = listOf(HomeScreenSeed.consentCard("w-two", 0, 2, 2, 1), HomeScreenSeed.consentCard("w-three", 0, 3, 3, 1)),
    )
    @get:Rule val chain: RuleChain = RuleChain.outerRule(seed).around(compose)
    private val dp get() = compose.activity.resources.displayMetrics.density

    private fun said(n: SemanticsNode): String =
        (n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ")
            ?: n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }).orEmpty()

    private fun node(prefix: String) = compose.onAllNodes(SemanticsMatcher(prefix) { said(it).startsWith(prefix) }).fetchSemanticsNodes().first()
    private fun texts(s: String) = compose.onAllNodes(SemanticsMatcher("text " + s) { n -> n.config.getOrNull(SemanticsProperties.Text)?.any { it.text == s } == true }, useUnmergedTree = true).fetchSemanticsNodes()
    private fun tiles() = compose.onAllNodes(SemanticsMatcher("consent tile") { said(it).startsWith("Needs OK") }).fetchSemanticsNodes().sortedBy { it.boundsInRoot.top }

    @Test fun the2x1And3x1TilesShowTheirTextOnOneRow() {
        compose.waitForIdle()
        val rows = tiles()
        assertEquals("both tiles are on screen", 2, rows.size)
        assertTrue("the cells are about 48 dp tall (" + rows[0].boundsInRoot.height / dp + ")", rows[0].boundsInRoot.height / dp in 40f..56f)
        assertEquals("2x1: the reason", 1, texts("Needs your OK").size)
        assertEquals("3x1: title, a dot and the reason", 1, texts("Needs OK \u00b7 Needs your OK").size)
    }

    @Test fun theTilesFillTheirCellsLessTheirOwnPadding() {
        compose.waitForIdle()
        val pitchW = node("AppB").boundsInRoot.left - node("AppA").boundsInRoot.left
        val pitchH = node("AppC").boundsInRoot.top - node("AppA").boundsInRoot.top
        val colLeft = node("AppA").boundsInRoot.left
        val (two, three) = tiles()
        val tol = 2f
        // A node's bounds are its whole layout node, the tile's own 2 dp frame padding included.
        assertEquals("2x1 is two cells wide, not the 240 dp cap", 2f * pitchW, two.boundsInRoot.width, tol)
        assertEquals("3x1 is three cells wide", 3f * pitchW, three.boundsInRoot.width, tol)
        assertEquals("2x1 is one cell tall", pitchH, two.boundsInRoot.height, tol)
        assertEquals("2x1 starts at its first cell", colLeft, two.boundsInRoot.left, tol)
        assertEquals("3x1 starts at its first cell", colLeft, three.boundsInRoot.left, tol)
        assertTrue("wider than the old 240 dp cap, or the test proves nothing (" + two.boundsInRoot.width / dp + " dp)", two.boundsInRoot.width / dp > 250f)
    }
}
