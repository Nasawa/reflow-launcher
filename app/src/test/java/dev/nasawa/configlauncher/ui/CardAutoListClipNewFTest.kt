package dev.nasawa.configlauncher.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.card.CardFixtures
import dev.nasawa.configlauncher.card.CardSpec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * New F: an `auto` list never draws a row or its `+N more` line partly cut at the card's bottom edge. Each line is
 * either laid out at its full height and fully inside the card, or not drawn. Card heights are swept in whole dp at
 * density 1, and each size gets a fresh composition. The clock is the pinned fixture clock.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w320dp-h711dp-xhdpi")
class CardAutoListClipNewFTest {
    @get:Rule val rule = createComposeRule()

    private val content = mutableStateOf<@Composable () -> Unit>({})
    private var started = false
    private val queue = """{"queue":["alpha","beta","gamma","delta","epsilon","zeta","eta","theta"]}"""
    private val rows = listOf("alpha", "beta", "gamma", "delta", "epsilon", "zeta", "eta", "theta")

    private fun card(nodes: String) = Json.parseToJsonElement(
        """{"id":"w-l","type":"card","requires":6,"page":"home","x":0,"y":0,"w":4,"h":3,"header":false,"layouts":{"4x3":[$nodes]}}"""
    ).jsonObject

    private val labelled = card("""{"type":"list","label":"Queue","items":"{data:queue}"}""")
    private val belowText = card("""{"type":"text","text":"Heading line"},{"type":"list","items":"{data:queue}"}""")

    private class Line(val text: String, val top: Float, val height: Float, val visibleHeight: Float, val bottom: Float)

    private fun draw(el: kotlinx.serialization.json.JsonObject, h: Int, fs: Float): Pair<androidx.compose.ui.geometry.Rect, List<Line>> {
        val v = CardView(CardSpec.parse(el)!!, CardFixtures.env(queue, CardFixtures.NOW), false, false)
        content.value = {
            key(el, h, fs) {
                CompositionLocalProvider(LocalDensity provides Density(1f, fs)) {
                    HomeThemed(false) {
                        Box(Modifier.testTag("root").size(304.dp, h.dp).background(Color.White)) {
                            CardTile(v, 76f, Modifier.size(304.dp, h.dp))
                        }
                    }
                }
            }
        }
        if (!started) { started = true; rule.setContent { content.value() } }
        rule.waitForIdle()
        val cardBounds = rule.onNodeWithTag("root").fetchSemanticsNode().boundsInRoot
        val lines = rule.onAllNodes(hasText("", substring = true), useUnmergedTree = true).fetchSemanticsNodes().map { n: SemanticsNode ->
            Line(
                n.config.getOrNull(SemanticsProperties.Text)?.joinToString() ?: "",
                n.positionInRoot.y, n.size.height.toFloat(), n.boundsInRoot.height, n.positionInRoot.y + n.size.height,
            )
        }
        return cardBounds to lines
    }

    private fun isMore(t: String) = t.contains("more")

    private fun sweep(el: kotlinx.serialization.json.JsonObject, checkRows: Boolean, checkMore: Boolean): List<String> {
        val problems = mutableListOf<String>()
        var sawMore = false
        var sawRow = false
        for (fs in listOf(1f, 1.3f, 2f)) {
            val seen = (20..240).map { h -> h to draw(el, h, fs) }
            val fullRow = seen.flatMap { it.second.second }.filter { it.text in rows }.maxOf { it.height }
            val fullMore = seen.flatMap { it.second.second }.filter { isMore(it.text) }.maxOfOrNull { it.height } ?: 0f
            for ((h, drawn) in seen) {
                val (cardBounds, lines) = drawn
                for (l in lines) {
                    val more = isMore(l.text)
                    val row = l.text in rows
                    if (more) sawMore = true
                    if (row) sawRow = true
                    if ((more && checkMore) || (row && checkRows)) {
                        val full = if (more) fullMore else fullRow
                        val whole = l.height >= full - 0.5f && l.visibleHeight >= full - 0.5f &&
                            l.top >= cardBounds.top - 0.5f && l.bottom <= cardBounds.bottom + 0.5f
                        if (!whole) problems += "fs=" + fs + " h=" + h + " '" + l.text + "' top=" + l.top + " height=" + l.height + " visible=" + l.visibleHeight + " full=" + full + " card=" + cardBounds.bottom
                    }
                }
            }
        }
        if (checkMore) assertTrue("the sweep drew a +N more line somewhere", sawMore)
        if (checkRows) assertTrue("the sweep drew item rows somewhere", sawRow)
        return problems
    }

    @Test fun theMoreLineOfAnAutoListIsWholeOrNotDrawn() {
        val problems = sweep(labelled, checkRows = false, checkMore = true) + sweep(belowText, checkRows = false, checkMore = true)
        assertEquals("partly drawn +N more lines:\n" + problems.joinToString("\n"), 0, problems.size)
    }

    @Test fun itemRowsOfAnAutoListAreWholeOrNotDrawn() {
        val problems = sweep(labelled, checkRows = true, checkMore = false) + sweep(belowText, checkRows = true, checkMore = false)
        assertEquals("partly drawn item rows:\n" + problems.joinToString("\n"), 0, problems.size)
    }

    @Test fun aMoreLineThatFitsWholeIsStillDrawn() {
        // Tall enough for the label and a whole +N more line, too short for a row: the line stays.
        val (_, lines) = draw(labelled, 60, 1f)
        assertTrue("more line drawn at h=60", lines.any { isMore(it.text) })
        val (_, below) = draw(belowText, 64, 1f)
        assertTrue("more line drawn below the text at h=64", below.any { isMore(it.text) })
    }
}
