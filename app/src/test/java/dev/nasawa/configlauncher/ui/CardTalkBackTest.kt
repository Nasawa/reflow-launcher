package dev.nasawa.configlauncher.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.card.CardFixtures
import dev.nasawa.configlauncher.card.CardSpec
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.Instant

/**
 * #419 / #420: TalkBack stops on a live card. Robolectric, fake clock (CardFixtures.NOW). A node is a TalkBack stop when it
 * merges its descendants or is a leaf with something to say; the card root is one traversal group so its stops stay together.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w320dp-h711dp-xhdpi")
class CardTalkBackTest {
    @get:Rule val rule = createComposeRule()

    private val usage = CardFixtures.card("card-usage", "w-usage")
    private val example = CardFixtures.card("card-example", "w-example")
    private val late = Instant.parse("2026-10-19T16:30:00Z")
    private val exampleData = """{"updatedAt":"2026-10-19T08:38:00-06:00","monitors":{"summary":"11/12","status":"warn"},
        "blog":{"title":"Scheduled maintenance on Friday evening","url":"https://status.example.com/post/1"},
        "siteA":{"value":"99.9%","status":"ok"},"siteB":{"value":"98.1%"},"unhealthy":["api.example.com","cdn.example.com"]}"""

    private fun show(v: CardView, w: Float = 304f, h: Float = 228f, onLong: () -> Unit = {}) {
        rule.setContent {
            HomeThemed(false) {
                Box(Modifier.size(w.dp, h.dp)) { CardTile(v, 76f, Modifier.size(w.dp, h.dp), onLongPress = onLong) }
            }
        }
        rule.waitForIdle()
    }

    private fun view(el: kotlinx.serialization.json.JsonObject, data: String?, now: Instant = CardFixtures.NOW) =
        CardView(CardSpec.parse(el)!!, CardFixtures.env(data, now), false)

    private fun node(desc: String) =
        rule.onNodeWithContentDescription(desc, useUnmergedTree = true).fetchSemanticsNode()

    @Test fun theContentRegionOfAHeaderlessCardMergesSoTalkBackCanStopOnTheMetricsAndProgress() {
        show(view(usage, CardFixtures.USAGE_DATA, late))
        val content = node("Agent usage, idle. Context 79 percent")
        assertTrue("content region merges its descendants, so it is a screen-reader stop", content.config.isMergingSemanticsOfDescendants)
        // #435: the card's own stop is a leaf first inside the card's traversal group, not the group itself
        // (a group node with unmerged children is left out of the traversal order and read at the window top).
        val stop = node("Agent usage, widget")
        assertTrue("the card's stop is a leaf", stop.children.isEmpty())
        assertTrue("inside the card's traversal group", stop.parent?.config?.getOrNull(SemanticsProperties.IsTraversalGroup) == true)
        assertEquals("index 0 inside the card group (CARD_NODE_TRAVERSAL)", 0f, stop.config.getOrNull(SemanticsProperties.TraversalIndex))
        assertTrue("card stop before content", 0f < content.config.getOrNull(SemanticsProperties.TraversalIndex)!!)
    }

    @Test fun eachMetricInARowIsInTheContentRegionSpokenInOrder() {
        val el = CardFixtures.spec(
            """{"id":"w-x","type":"card","requires":6,"page":"home","x":0,"y":0,"w":4,"h":2,"title":"Sites","header":false,
               "layouts":{"4x2":[{"type":"row","children":[
                 {"type":"metric","label":"CPU","value":"12"},
                 {"type":"metric","label":"RAM","value":"34"}
               ]}]}}""")
        show(CardView(el, CardFixtures.env(null), false), 304f, 152f)
        val content = node("CPU, 12. RAM, 34")
        assertTrue(content.config.isMergingSemanticsOfDescendants)
        val said = content.config.getOrNull(SemanticsProperties.ContentDescription)!!.single()
        assertTrue("CPU before RAM: $said", said.indexOf("CPU, 12") < said.indexOf("RAM, 34"))
    }

    @Test fun aMissingMetricValueIsSpokenAsNoValueNotALiteralDash() {
        assertEquals("Used, no value", spokenNoValue("Used —", "no value"))
        assertEquals("updated, no value, ago", spokenNoValue("updated — ago", "no value"))
        assertEquals("CPU, no value", spokenNoValue("CPU, —", "no value"))
        assertEquals("ok, no value, thanks", spokenNoValue("ok —, thanks", "no value"))
        assertEquals("ok, no value, thanks", spokenNoValue("ok, —, thanks", "no value"))
        assertEquals("foo, no value.", spokenNoValue("foo —.", "no value"))
        assertEquals("no value, ago", spokenNoValue("— ago", "no value"))
        assertEquals("no value", spokenNoValue("—", "no value"))
        val el = CardFixtures.spec(
            """{"id":"w-x","type":"card","requires":6,"page":"home","x":0,"y":0,"w":4,"h":2,"title":"Sites","header":false,
               "layouts":{"4x2":[{"type":"metric","label":"CPU","value":"{data:missing}"}]}}""")
        show(CardView(el, CardFixtures.env("{}"), false), 304f, 152f)
        rule.onNodeWithContentDescription("CPU, no value", useUnmergedTree = true).assertExists()
        rule.onNodeWithContentDescription("—", substring = true, useUnmergedTree = true).assertDoesNotExist()
        // The drawn placeholder is still the dash.
        rule.onNodeWithText("—", useUnmergedTree = true).assertExists()
    }

    @Test fun theStaleCornerFollowsTheContentInsideTheCardGroupAndIsNotActionable() {
        var longs = 0
        show(view(usage, CardFixtures.USAGE_DATA, late), onLong = { longs++ })
        val root = node("Agent usage, widget").parent!!
        assertTrue("the card's stop sits in the card's traversal group", root.config.getOrNull(SemanticsProperties.IsTraversalGroup) == true)
        val content = node("Agent usage, idle. Context 79 percent")
        val stale = node("stale, as of 08:38")
        val contentIndex = content.config.getOrNull(SemanticsProperties.TraversalIndex) ?: 0f
        val staleIndex = stale.config.getOrNull(SemanticsProperties.TraversalIndex) ?: 0f
        assertTrue("content ($contentIndex) is before stale ($staleIndex)", contentIndex < staleIndex)
        assertTrue("stale is inside the card", stale.boundsInRoot.left >= root.boundsInRoot.left - 1f && stale.boundsInRoot.right <= root.boundsInRoot.right + 1f)
        assertNull("the corner ▲ is not an actionable node", stale.config.getOrNull(SemanticsActions.OnClick))
        assertEquals("long-press stays on the card, not on ▲", 0, longs)
    }

    @Test fun aHeaderStaleLineFollowsTheContentAndIsNotActionable() {
        var longs = 0
        show(view(example, exampleData, late), onLong = { longs++ })
        val stale = node("stale, as of 08:38")
        val contentIndex = rule.onAllNodes(SemanticsMatcher("merging content") { it.config.isMergingSemanticsOfDescendants && it.config.getOrNull(SemanticsProperties.TraversalIndex) == 1f }, useUnmergedTree = true)
            .fetchSemanticsNodes().single().config.getOrNull(SemanticsProperties.TraversalIndex)
        val staleIndex = stale.config.getOrNull(SemanticsProperties.TraversalIndex)
        assertEquals(1f, contentIndex)
        assertEquals(2f, staleIndex)
        assertNull("the stale header row is not an actionable node", stale.config.getOrNull(SemanticsActions.OnClick))
        assertEquals("long-press stays on the card, not on the stale row", 0, longs)
    }

    @Test fun aReloadButtonIsSpokenAsReloadDataAndRoleButtonDoesNotRepeatTheWord() {
        show(view(example, exampleData))
        val refresh = node("Reload data")
        assertEquals(Role.Button, refresh.config.getOrNull(SemanticsProperties.Role))
        assertEquals("Reload data", refresh.config.getOrNull(SemanticsProperties.ContentDescription)!!.single())
        rule.onNodeWithContentDescription("Refresh, button", useUnmergedTree = true).assertDoesNotExist()
        rule.onNodeWithContentDescription("Reload data, button", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun anOpenLinkIconIsSpokenAsOpenHostNeverPathOrQuery() {
        show(view(example, exampleData))
        val icon = node("Open status.example.org")
        assertEquals(Role.Button, icon.config.getOrNull(SemanticsProperties.Role))
        val said = icon.config.getOrNull(SemanticsProperties.ContentDescription)!!.single()
        assertFalse("path or query must not be read: $said", "/" in said || "?" in said)
        rule.onNodeWithContentDescription("Open link", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun metricsAreReadBeforeActionsEvenWhenTheActionsAreDrawnAbove() {
        val el = CardFixtures.spec(
            """{"id":"w-x","type":"card","requires":6,"page":"home","x":0,"y":0,"w":4,"h":2,"title":"Sites","header":false,
               "capabilities":[{"kind":"data.file"},{"kind":"ui.reload"},{"kind":"ui.openUrl"}],
               "data":{"staleAfter":"PT15M"},
               "layouts":{"4x2":[
                 {"type":"row","children":[
                   {"type":"button","label":"Refresh","tap":{"kind":"ui.reload"}},
                   {"type":"icon","name":"open_in_new","tap":{"kind":"ui.openUrl","url":"https://metrics.example.com/path?q=1"}}
                 ]},
                 {"type":"row","children":[
                   {"type":"metric","label":"CPU","value":"12"},
                   {"type":"metric","label":"RAM","value":"34"}
                 ]}
               ]}}""")
        show(CardView(el, CardFixtures.env("""{"updatedAt":"2026-10-19T08:38:00-06:00"}""", late), false), 304f, 228f)
        val content = node("CPU, 12. RAM, 34")
        val refresh = node("Reload data")
        val link = node("Open metrics.example.com")
        val stale = node("stale, as of 08:38")
        val c = content.config.getOrNull(SemanticsProperties.TraversalIndex) ?: 0f
        val a1 = refresh.config.getOrNull(SemanticsProperties.TraversalIndex) ?: 0f
        val a2 = link.config.getOrNull(SemanticsProperties.TraversalIndex) ?: 0f
        val s = stale.config.getOrNull(SemanticsProperties.TraversalIndex) ?: 0f
        assertTrue("metrics ($c) must be read before Refresh ($a1)", c < a1)
        assertTrue("metrics ($c) must be read before the open-link icon ($a2)", c < a2)
        assertTrue("actions ($a1, $a2) must be read before the stale line ($s)", a1 < s && a2 < s)
        assertEquals("Open metrics.example.com", link.config.getOrNull(SemanticsProperties.ContentDescription)!!.single())
    }
}
