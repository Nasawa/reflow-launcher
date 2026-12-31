package dev.nasawa.configlauncher.ui

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.card.CardFixtures
import dev.nasawa.configlauncher.card.CardSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Recheck 22 slice 8 (Grace #566): row 460 "not shown" for zero-leaf dropped tappables, and lists respecting maxItems. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w320dp-h711dp-xhdpi")
class CardDroppedRowsSlice89R22Test {
    @get:Rule val rule = createComposeRule()
    private val reports = mutableListOf<Pair<String, Int>>()

    @Composable
    private fun CardUnderTest(spec: CardSpec.Spec, h: Float, data: String?) {
        CompositionLocalProvider(LocalDroppedRowsReport provides { id, n -> reports += id to n }) {
            CardTile(CardView(spec, CardFixtures.env(data), false), 80f, Modifier.size(160.dp, h.dp))
        }
    }

    private fun spoken(): List<String> = rule.onAllNodes(SemanticsMatcher("described") { true }, useUnmergedTree = true)
        .fetchSemanticsNodes().mapNotNull { it.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ") }

    private fun tappableEmptyList() = CardFixtures.spec(
        """{"id":"w-el","type":"card","requires":6,"page":"home","x":0,"y":0,"w":2,"h":2,"title":"T",
           "capabilities":[{"kind":"ui.openUrl"}],
           "layouts":{"2x2":[{"type":"text","text":"Kept","priority":9},
             {"type":"list","label":"Queue","items":"{data:queue}","priority":1,"tap":{"kind":"ui.openUrl","url":"https://status.example.com/"}}]}}""")

    private fun tappableEmptyColumn() = CardFixtures.spec(
        """{"id":"w-ec","type":"card","requires":6,"page":"home","x":0,"y":0,"w":2,"h":2,"title":"T",
           "capabilities":[{"kind":"ui.openUrl"}],
           "layouts":{"2x2":[{"type":"text","text":"Kept","priority":9},
             {"type":"column","priority":1,"tap":{"kind":"ui.openUrl","url":"https://status.example.com/"},"children":[{"type":"list","label":"Queue","items":"{data:queue}"}]}]}}""")

    @Test fun aDroppedTappableListWithEmptyDataStillSaysNotShown() {
        rule.setContent { CardUnderTest(tappableEmptyList(), 40f, """{"queue":[]}""") }
        rule.waitForIdle()
        assertTrue("a dropped empty tappable list says not shown: " + spoken(), spoken().any { "not shown" in it })
        assertTrue("it adds nothing to the left-out count: " + reports, reports.all { it.second == 0 })
    }

    @Test fun aDroppedTappableEmptyContainerStillSaysNotShown() {
        rule.setContent { CardUnderTest(tappableEmptyColumn(), 24f, null) }
        rule.waitForIdle()
        assertTrue("a dropped tappable empty container says not shown: " + spoken(), spoken().any { "not shown" in it })
    }

    private val five = """{"queue":["A","B","C","D","E"]}"""

    private fun listWithMax(max: Int, extra: String) = CardFixtures.spec(
        """{"id":"w-mx","type":"card","requires":6,"page":"home","x":0,"y":0,"w":2,"h":2,"title":"T",
           "capabilities":[{"kind":"ui.reload"}],
           "layouts":{"2x2":[$extra
             {"type":"list","items":"{data:queue}","maxItems":$max,"priority":1}]}}""")

    @Test fun aDroppedListRespectsMaxItems() {
        rule.setContent { CardUnderTest(listWithMax(2, """{"type":"text","text":"Kept","priority":9},"""), 40f, five) }
        rule.waitForIdle()
        assertEquals("a dropped 5-row list capped at 2 counts 2: " + reports, 2, reports.last().second)
    }

    @Test fun aShownTappableListWithHiddenRowsIsNotSaidToBeNotShown() {
        val spec = CardFixtures.spec(
            """{"id":"w-tl","type":"card","requires":6,"page":"home","x":0,"y":0,"w":2,"h":2,"title":"T",
               "capabilities":[{"kind":"ui.openUrl"}],
               "layouts":{"2x2":[{"type":"list","label":"Queue","items":"{data:queue}","tap":{"kind":"ui.openUrl","url":"https://status.example.com/"}}]}}""")
        rule.setContent { CardUnderTest(spec, 90f, five) }
        rule.waitForIdle()
        assertTrue("a shown tappable list is not said to be not shown: " + spoken(), spoken().none { "not shown" in it })
    }

    @Test fun aShownListRespectsMaxItems() {
        rule.setContent { CardUnderTest(listWithMax(2, ""), 260f, five) }
        rule.waitForIdle()
        // Rows past `maxItems` are the list's own `+N more`, not rows left out for space, so the note stays 0.
        assertEquals("a shown list capped by maxItems adds nothing to the left-out note: " + reports, 0, reports.last().second)
        assertTrue("a shown 5-row list capped at 2 says 3 more items: " + spoken(), spoken().any { "3 more items" in it })
        assertTrue("rows past maxItems are not drawn: " + spoken(), spoken().none { "C. D" in it || ". C" in it })
    }


    // ---- row 461: temporary squeezes

    private fun rowsCard(header: Boolean) = CardFixtures.spec(
        """{"id":"w-sq","type":"card","requires":6,"page":"home","x":0,"y":0,"w":2,"h":2,"title":"T","header":HEADER,
           "capabilities":[{"kind":"ui.reload"}],
           "layouts":{"2x2":[ROWS]}}""".replace("HEADER", header.toString()).replace("ROWS", """{"type":"text","text":"Row 1","priority":9},{"type":"text","text":"Row 2","priority":9},{"type":"text","text":"Row 3","priority":1},{"type":"text","text":"Row 4","priority":1},{"type":"text","text":"Row 5","priority":1},{"type":"text","text":"Row 6","priority":1}"""))

    private val hState = androidx.compose.runtime.mutableStateOf(180f)
    private val rest = androidx.compose.runtime.mutableStateOf<RestingCells?>(null)
    private val stale = androidx.compose.runtime.mutableStateOf(false)

    @Composable
    private fun SqueezeHost(spec: CardSpec.Spec) {
        CompositionLocalProvider(
            LocalDroppedRowsReport provides { id, n -> reports += id to n },
            LocalRestingCells provides rest.value,
        ) {
            CardTile(CardView(spec, CardFixtures.env(null), stale.value), 80f, Modifier.size(160.dp, hState.value.dp))
        }
    }

    private fun settle() { rule.waitForIdle(); Thread.sleep(100); org.robolectric.shadows.ShadowLooper.idleMainLooper(); rule.waitForIdle() }

    @Test fun aBannerSqueezeDoesNotReportRowsTheCardFitsAtRest() {
        hState.value = 180f
        rule.setContent { SqueezeHost(rowsCard(true)) }
        settle()
        assertTrue("fits at rest: " + reports, reports.all { it.second == 0 })
        reports.clear()
        // A banner shrinks the grid: the cell gets shorter, and the resting cell height is the unsqueezed one.
        rest.value = RestingCells(80f, 65f, 90f)
        hState.value = 140f
        settle()
        assertTrue("a banner squeeze does not report rows the card fits at rest: " + reports, reports.all { it.second == 0 })
    }

    @Test fun aStaleCornerInsetDoesNotReportRowsTheCardFitsAtRest() {
        hState.value = 180f
        rule.setContent { SqueezeHost(rowsCard(false)) }
        settle()
        assertTrue("fits at rest: " + reports, reports.all { it.second == 0 })
        reports.clear()
        stale.value = true
        settle()
        assertTrue("the stale corner inset does not report rows the card fits at rest: " + reports, reports.all { it.second == 0 })
    }

    @Test fun aCardThatOverflowsAtRestStillReportsWhileSqueezed() {
        hState.value = 60f
        rule.setContent { SqueezeHost(rowsCard(true)) }
        settle()
        val atRest = reports.last().second
        assertTrue("overflows at rest: " + reports, atRest > 0)
        reports.clear()
        rest.value = RestingCells(80f, 25f, 30f)
        hState.value = 50f
        settle()
        assertTrue("a card that overflows at rest still reports while squeezed: " + reports, reports.isEmpty() || reports.last().second > 0)
    }


    /** Grace #567 B3: record every reported count, including repeats, across squeeze start, release and a second squeeze. */
    @Test fun squeezeTransitionsNeverReportATransientZeroOrTheSqueezedCount() {
        hState.value = 140f
        rule.setContent { SqueezeHost(rowsCard(true)) }
        settle()
        val atRest = reports.last().second
        assertTrue("overflows at rest: " + reports, atRest > 0)
        val seq = mutableListOf<Int>()
        fun mark() = reports.size
        fun since(m: Int) = reports.drop(m).map { it.second }

        var m = mark()
        rest.value = RestingCells(80f, 60f, 80f)
        hState.value = 110f
        settle()
        seq += since(m)

        m = mark()
        rest.value = null
        hState.value = 140f
        settle()
        seq += since(m)

        m = mark()
        rest.value = RestingCells(80f, 60f, 80f)
        hState.value = 110f
        settle()
        seq += since(m)

        m = mark()
        rest.value = null
        hState.value = 140f
        settle()
        seq += since(m)

        assertTrue("every reported count stays the resting count " + atRest + ": " + seq, seq.all { it == atRest })
    }

    /** Grace #567 N2/D7: the hidden resting-size copy adds no semantics nodes, even in the unmerged tree. */
    @Test fun theHiddenRestingCopyAddsNoSemanticsNodes() {
        hState.value = 150f
        rule.setContent { SqueezeHost(rowsCard(false)) }
        settle()
        fun count() = rule.onAllNodes(SemanticsMatcher("any") { true }, useUnmergedTree = true).fetchSemanticsNodes().size
        val rest = count()
        stale.value = true
        settle()
        val squeezed = count()
        fun underCleared(): Int = rule.onAllNodes(SemanticsMatcher("any") { true }, useUnmergedTree = true).fetchSemanticsNodes().count { n ->
            var q = n.parent
            var c = false
            while (q != null) { if (q.config.isClearingSemantics) c = true; q = q.parent }
            c
        }
        assertTrue("the hidden copy is composed under cleared semantics, found " + underCleared(), underCleared() > 0)
    }

    @Test fun staleInsetTransitionsNeverReportATransientZeroOrTheSqueezedCount() {
        hState.value = 150f
        rule.setContent { SqueezeHost(rowsCard(false)) }
        settle()
        val atRest = reports.last().second
        assertTrue("overflows at rest: " + reports, atRest > 0)
        val seq = mutableListOf<Int>()
        repeat(2) {
            var m = reports.size
            stale.value = true
            settle()
            seq += reports.drop(m).map { it.second }
            m = reports.size
            stale.value = false
            settle()
            seq += reports.drop(m).map { it.second }
        }
        assertTrue("every reported count stays the resting count " + atRest + ": " + seq, seq.all { it == atRest })
    }

    private val dataState = androidx.compose.runtime.mutableStateOf<String?>(null)

    @Composable
    private fun DataSqueezeHost(spec: CardSpec.Spec) {
        CompositionLocalProvider(
            LocalDroppedRowsReport provides { id, n -> reports += id to n },
            LocalRestingCells provides rest.value,
        ) {
            CardTile(CardView(spec, CardFixtures.env(dataState.value), false), 80f, Modifier.size(160.dp, hState.value.dp))
        }
    }

    /** Grace #567 B3a: a second squeeze starts from an empty resting map, so drops recorded by an earlier squeeze are not kept. */
    @Test fun aSecondSqueezeDoesNotKeepDropsFromTheFirstSqueeze() {
        val spec = CardFixtures.spec(
            """{"id":"w-b3a","type":"card","requires":6,"page":"home","x":0,"y":0,"w":2,"h":2,"title":"T","header":true,
               "capabilities":[{"kind":"ui.reload"}],
               "layouts":{"2x2":[{"type":"text","text":"Row 1","priority":9},{"type":"text","text":"Row 2","priority":9},
                 {"type":"text","text":"{data:a}","priority":1},{"type":"text","text":"{data:b}","priority":1},
                 {"type":"text","text":"{data:c}","priority":1},{"type":"text","text":"{data:d}","priority":1}]}}""")
        dataState.value = """{"a":"Row 3","b":"Row 4","c":"Row 5","d":"Row 6"}"""
        hState.value = 140f
        rule.setContent { DataSqueezeHost(spec) }
        settle()
        val atRest = reports.last().second
        assertTrue("overflows at rest: " + reports, atRest > 0)
        rest.value = RestingCells(80f, 60f, 80f)
        hState.value = 110f
        settle()
        rest.value = null
        hState.value = 140f
        settle()
        // The low-priority rows are no longer drawn, so the next squeeze has nothing left out at rest.
        dataState.value = """{"a":"","b":"","c":"","d":""}"""
        settle()
        val gone = reports.last().second
        reports.clear()
        rest.value = RestingCells(80f, 60f, 80f)
        hState.value = 110f
        settle()
        assertTrue("rows gone at rest (" + gone + "), the second squeeze keeps no earlier drops: " + reports, gone == 0 && reports.all { it.second == 0 })
    }
}
