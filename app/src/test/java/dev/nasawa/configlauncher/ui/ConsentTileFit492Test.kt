package dev.nasawa.configlauncher.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.config.Elements
import dev.nasawa.configlauncher.consent.ConsentUi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * #492 item 6b (Pragma, ux.md section 17.3): a consent tile's content fits the height it has. Landscape 2x1 and 3x1 tiles are
 * about 40 dp tall inside their padding, too short for the stacked shield, title and reason: they get one centred row.
 * 1 dp = 1 px here. A tile's inner height is its height minus 2 dp frame padding on each side and 6 dp content padding on each side (16 dp).
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-mdpi")
class ConsentTileFit492Test {
    @get:Rule val rule = createComposeRule()

    private fun tile(w: Int, h: Int) = ConsentUi.Tile("w-ok", Elements.Placement("p0", 0, 0, w, h), "Gallery", ConsentUi.Reason.NeedsOk, null)

    /** A tile [w] x [h] cells in a box [boxW] x [boxH] dp; its inner height is [boxH] - 16 dp. */
    private fun show(w: Int, h: Int, boxW: Int, boxH: Int) {
        rule.setContent {
            MaterialTheme {
                Box(Modifier.size(boxW.dp, boxH.dp).testTag("host")) {
                    ConsentTile(tile(w, h), onReview = {}, modifier = Modifier.testTag("tile"))
                }
            }
        }
        rule.waitForIdle()
    }

    /** How many lines the text node laid out. */
    private fun lines(n: androidx.compose.ui.semantics.SemanticsNode): Int {
        val out = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        n.config.getOrNull(androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult)?.action?.invoke(out)
        return out.single().lineCount
    }

    private fun out(n: androidx.compose.ui.semantics.SemanticsNode): Boolean {
        val o = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        n.config.getOrNull(androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult)?.action?.invoke(o)
        return o.single().hasVisualOverflow
    }

    private fun texts(s: String) = rule.onAllNodesWithText(s, useUnmergedTree = true).fetchSemanticsNodes()
    private val reason = "Needs your OK"

    /** #498: the heights are the tile's inside its 2 dp frame padding; the row is measured inside its own 4 dp, the column inside 6 dp. */
    @Test fun theBoundariesAre36DpInside4DpAnd56DpInside6DpWithAHalfDpTolerance() {
        assertEquals("44 dp is 36 inside 4 dp: the row, at the boundary", ConsentFit.Row, consentFit(44.dp, 2))
        assertEquals("a hair under, inside the tolerance", ConsentFit.Row, consentFit(43.6.dp, 2))
        assertEquals("43.4 dp is 35.4 inside 4 dp", ConsentFit.ShieldOnly, consentFit(43.4.dp, 2))
        assertEquals(ConsentFit.Row, consentFit(67.4.dp, 3))
        assertEquals("68 dp is 56 inside 6 dp: stacked, at the boundary", ConsentFit.Stacked, consentFit(68.dp, 2))
        assertEquals("a hair under, inside the tolerance", ConsentFit.Stacked, consentFit(67.6.dp, 2))
        assertEquals("one cell wide never gets the row", ConsentFit.ShieldOnly, consentFit(50.dp, 1))
        assertEquals("tall is stacked at any width", ConsentFit.Stacked, consentFit(92.dp, 1))
    }

    @Test fun aFortyEightDpTileIsTheRowAndFortySevenIsNot() {
        // The tile node is its host less 2 dp frame padding either side: 48 dp (the A51's landscape 2x1) is 44 dp here.
        assertEquals(ConsentFit.Row, consentFit(48.dp - 4.dp, 2))
        assertEquals(ConsentFit.Row, consentFit(47.6.dp - 4.dp, 2))
        assertEquals(ConsentFit.ShieldOnly, consentFit(47.dp - 4.dp, 2))
    }

    @Test fun theRowTextIsTheReasonAloneAtTwoWideAndTitleDotReasonFromThree() {
        assertEquals(reason, consentRowText("Gallery", reason, 2))
        assertEquals("Gallery \u00b7 " + reason, consentRowText("Gallery", reason, 3))
        assertEquals(reason, consentRowText(null, reason, 4))
    }

    @Test fun aShortTwoByOneTileIsOneRowWithTheReasonOnly() {
        show(2, 1, 160, 56) // inner 40
        assertEquals("the reason is shown", 1, texts(reason).size)
        assertEquals("the title is not", 0, texts("Gallery").size)
        val node = texts(reason).single()
        assertEquals("one line, not wrapped", 1, lines(node))
        val tile = rule.onNodeWithTag("tile").fetchSemanticsNode().boundsInRoot
        assertTrue("inside the tile vertically", node.boundsInRoot.top >= tile.top && node.boundsInRoot.bottom <= tile.bottom)
        val mid = (node.boundsInRoot.top + node.boundsInRoot.bottom) / 2
        assertTrue("centred in the tile (" + mid + " in " + tile.top + ".." + tile.bottom + ")", kotlin.math.abs(mid - (tile.top + tile.bottom) / 2) <= 2f)
    }

    @Test fun aShortThreeByOneTileIsOneRowWithTitleDotReason() {
        show(3, 1, 240, 56)
        assertEquals(1, texts("Gallery \u00b7 " + reason).size)
        assertEquals("and no separate title or reason line", 0, texts(reason).size)
        assertEquals("one line", 1, lines(texts("Gallery \u00b7 " + reason).single()))
    }

    @Test fun aLongTitleIsEllipsisedOnTheOneLine() {
        rule.setContent {
            MaterialTheme {
                Box(Modifier.size(120.dp, 56.dp)) {
                    ConsentTile(ConsentUi.Tile("w-ok", Elements.Placement("p0", 0, 0, 3, 1), "A very long widget name that cannot fit here", ConsentUi.Reason.NeedsOk, null),
                        onReview = {}, modifier = Modifier.testTag("tile"))
                }
            }
        }
        rule.waitForIdle()
        val node = rule.onAllNodesWithText("A very long widget name that cannot fit here \u00b7 " + reason, useUnmergedTree = true).fetchSemanticsNodes().single()
        assertEquals("one line even when it does not fit", 1, lines(node))
        assertTrue("and it was cut", out(node))
    }

    /** #498: the A51's landscape cells are 48 dp tall (126 px at 2.625); the tile showed only the shield (inside 6 dp it was 32 dp). */
    @Test fun aFortyEightDpTwoByOneTileIsTheRowWithTheReason() {
        show(2, 1, 160, 48)
        assertEquals("the reason is shown", 1, texts(reason).size)
        assertEquals("the title is not", 0, texts("Gallery").size)
        val node = texts(reason).single()
        assertEquals(1, lines(node))
        val tile = rule.onNodeWithTag("tile").fetchSemanticsNode().boundsInRoot
        assertTrue("inside the tile vertically", node.boundsInRoot.top >= tile.top && node.boundsInRoot.bottom <= tile.bottom)
    }

    @Test fun aFortyEightDpThreeByOneTileIsTheRowWithTitleDotReason() {
        show(3, 1, 240, 48)
        assertEquals(1, texts("Gallery \u00b7 " + reason).size)
        assertEquals(1, lines(texts("Gallery \u00b7 " + reason).single()))
    }

    @Test fun theA51sRealPixelsGiveTheRowToo() {
        // 126 px at 2.625 px per dp is 48 dp, and the tile's own 2 dp padding is rounded to whole pixels.
        rule.setContent {
            androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(2.625f)) {
                MaterialTheme {
                    Box(Modifier.size(with(androidx.compose.ui.platform.LocalDensity.current) { 420.toDp() }, with(androidx.compose.ui.platform.LocalDensity.current) { 126.toDp() })) {
                        ConsentTile(tile(2, 1), onReview = {}, modifier = Modifier.testTag("tile"))
                    }
                }
            }
        }
        rule.waitForIdle()
        assertEquals("the reason is shown at 126 px", 1, texts(reason).size)
    }

    @Test fun veryShortTilesShowOnlyTheShield() {
        show(2, 1, 160, 44) // inner 28
        assertEquals(0, texts(reason).size)
        assertEquals(0, texts("Gallery").size)
    }

    @Test fun oneByOneIsAlwaysTheShieldAlone() {
        show(1, 1, 60, 60) // inner 44, one wide
        assertEquals(0, texts(reason).size)
        assertEquals(0, texts("Gallery").size)
    }

    @Test fun aTallTileKeepsTheStackedColumnUnchanged() {
        show(2, 2, 160, 140) // inner 124
        assertEquals("title", 1, texts("Gallery").size)
        assertEquals("reason", 1, texts(reason).size)
        val title = texts("Gallery").single().boundsInRoot; val why = texts(reason).single().boundsInRoot
        assertTrue("the reason is under the title (stacked)", why.top >= title.bottom - 1f)
    }

    @Test fun aTallTwoByOneKeepsTheStackedColumnWithoutATitle() {
        show(2, 1, 160, 100) // inner 84: the existing 2x1 rule, no title
        assertEquals(0, texts("Gallery").size)
        assertEquals(1, texts(reason).size)
    }

    @Test fun theAccessibilityNodeIsTheSameInEveryFit() {
        val said = mutableListOf<String?>()
        for ((w, h, bw, bh) in listOf(listOf(2, 1, 160, 56), listOf(2, 1, 160, 44), listOf(2, 2, 160, 140))) {
            val local = createRuleless(w, h, bw, bh)
            said += local
        }
        assertEquals("one node, the same words, whatever is drawn: " + said, 1, said.distinct().size)
    }

    private fun createRuleless(w: Int, h: Int, bw: Int, bh: Int): String? {
        // Recompose the same rule's content with another size (setContent is once per rule, so a state drives it).
        if (!started) {
            started = true
            rule.setContent {
                val s = size.value
                MaterialTheme {
                    Box(Modifier.size(s.third.dp, s.fourth.dp)) {
                        ConsentTile(tile(s.first, s.second), onReview = {}, modifier = Modifier.testTag("tile"))
                    }
                }
            }
        }
        size.value = Quad(w, h, bw, bh)
        rule.waitForIdle()
        return rule.onNodeWithTag("tile").fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ")
    }

    private data class Quad(val first: Int, val second: Int, val third: Int, val fourth: Int)
    private var started = false
    private val size = androidx.compose.runtime.mutableStateOf(Quad(2, 1, 160, 56))
}
