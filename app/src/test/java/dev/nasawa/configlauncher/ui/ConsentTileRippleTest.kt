package dev.nasawa.configlauncher.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.Interaction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.config.Elements
import dev.nasawa.configlauncher.consent.ConsentUi
import androidx.compose.ui.node.invalidateDraw
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * #469 item 2 (Pragma, ux.md section 17.3): a consent tile shows a bounded white ripple from finger-down until release or
 * cancel, for a short tap and a long-press hold alike, in all four states; it stays inside the tile's 12 dp frame
 * (never in the 2 dp outer padding or past the corners). The focus ring, the Enter key and the TalkBack node are as before.
 * 1 dp = 1 px here, so the pixel positions below are dp.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-mdpi")
class ConsentTileRippleTest {
    @get:Rule val rule = createComposeRule()

    private val states = ConsentUi.Reason.values().toList()

    private val current = androidx.compose.runtime.mutableStateOf(ConsentUi.Reason.NeedsOk)

    private fun tile(reason: ConsentUi.Reason) = ConsentUi.Tile("w-ok", Elements.Placement("p0", 0, 0, 2, 2), "Needs OK", reason,
        null)

    private class Probe {
        val source = MutableInteractionSource()
        val seen = mutableListOf<Interaction>()
        var reviews = 0
        var longs = 0
        val kinds get() = seen.map { it::class.java.simpleName }
    }

    /** A 120 dp black host, so a white ripple over the tile's translucent white fill is easy to read in the pixels. */
    private var shown: Probe? = null

    private fun show(reason: ConsentUi.Reason, p: Probe = Probe()): Probe {
        current.value = reason
        if (shown == null) {
            shown = p
            rule.setContent {
                MaterialTheme {
                    LaunchedEffect(p.source) { p.source.interactions.collect { p.seen += it } }
                    Box(Modifier.size(120.dp).background(Color.Black).testTag("host")) {
                        androidx.compose.runtime.key(current.value) {
                            ConsentTile(tile(current.value), onReview = { p.reviews++ }, onLongPress = { p.longs++ }, pressSource = p.source,
                                modifier = Modifier.testTag("tile"))
                        }
                    }
                }
            }
        }
        rule.waitForIdle()
        return shown!!.also { it.seen.clear(); it.reviews = 0; it.longs = 0 }
    }

    // ---- press-down / release / cancel, in every state ----

    @Test fun aShortTapPressesOnDownAndReleasesOnUpInEveryState() {
        for (r in states) {
            val p = show(r)
            rule.onNodeWithTag("tile").performTouchInput { down(center) }
            rule.waitForIdle()
            assertEquals("$r: pressed while the finger is down", listOf("Press"), p.kinds)
            assertEquals("$r: not opened before the finger lifts", 0, p.reviews)
            rule.onNodeWithTag("tile").performTouchInput { up() }
            rule.waitForIdle()
            assertEquals("$r: press then release", listOf("Press", "Release"), p.kinds)
            assertEquals("$r: the tap still opens Review", 1, p.reviews)
            assertEquals("$r: a tap is not a long press", 0, p.longs)
            assertTrue("$r: release belongs to the press", (p.seen[1] as PressInteraction.Release).press === p.seen[0])
        }
    }

    @Test fun aLongPressHoldStaysPressedUntilTheFingerLifts() {
        val p = show(ConsentUi.Reason.NeedsOk)
        rule.onNodeWithTag("tile").performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(1_000)
        rule.waitForIdle()
        assertEquals("the hold opened the item sheet once", 1, p.longs)
        assertEquals("still pressed after the long press fired: no release yet", listOf("Press"), p.kinds)
        rule.onNodeWithTag("tile").performTouchInput { up() }
        rule.waitForIdle()
        assertEquals(listOf("Press", "Release"), p.kinds)
        assertEquals("a long press does not also open Review", 0, p.reviews)
    }

    @Test fun aCancelledTouchClearsThePressInEveryState() {
        for (r in states) {
            val p = show(r)
            rule.onNodeWithTag("tile").performTouchInput { down(center); cancel() }
            rule.waitForIdle()
            assertEquals("$r: press then cancel", listOf("Press", "Cancel"), p.kinds)
            assertTrue("$r: cancel belongs to the press", (p.seen[1] as PressInteraction.Cancel).press === p.seen[0])
            assertEquals("$r: a cancelled touch opens nothing", 0, p.reviews + p.longs)
        }
    }

    @Test fun draggingOffTheTileCancelsThePress() {
        val p = show(ConsentUi.Reason.Off)
        rule.onNodeWithTag("tile").performTouchInput { down(center); moveTo(Offset(-400f, -400f)); up() }
        rule.waitForIdle()
        assertEquals(listOf("Press", "Cancel"), p.kinds)
        assertEquals(0, p.reviews)
    }

    // ---- the ripple itself: white, bounded to the 12 dp frame inside the 2 dp padding ----

    private fun pixels(): PixelMap = rule.onNodeWithTag("host").captureToImage().toPixelMap()

    /** The platform ripple's host views under the window (they are views, so a pixel capture does not see them). */
    private fun rippleViews(): List<android.view.View> {
        val out = mutableListOf<android.view.View>()
        fun walk(v: android.view.View) {
            if (v.javaClass.simpleName == "RippleHostView") out += v
            (v as? android.view.ViewGroup)?.let { g -> for (i in 0 until g.childCount) walk(g.getChildAt(i)) }
        }
        walk((rule.onRoot().fetchSemanticsNode().root as android.view.View).rootView)
        return out
    }

    private fun pressedRipples() = rippleViews().filter { android.R.attr.state_pressed in (it.background?.state ?: IntArray(0)).toList() }

    @Test fun theRealRippleIsBoundedToTheTileAndPressedOnlyWhileTheFingerIsDown() {
        for (r in states) {
            show(r)
            rule.onNodeWithTag("host").performTouchInput { down(Offset(60f, 60f)) }
            rule.mainClock.advanceTimeBy(300)
            val live = rippleViews()
            assertEquals("$r: one ripple under the finger", 1, live.size)
            // The tile is the 120 dp host less its 2 dp padding on each side. An unbounded ripple would be a larger circle.
            assertEquals("$r: bounded to the tile's width", 116, live[0].width)
            assertEquals("$r: bounded to the tile's height", 116, live[0].height)
            assertEquals("$r: pressed while the finger is down", 1, pressedRipples().size)
            rule.onNodeWithTag("host").performTouchInput { up() }
            rule.mainClock.advanceTimeBy(300)
            assertEquals("$r: cleared on release", 0, pressedRipples().size)
            rule.onNodeWithTag("host").performTouchInput { down(Offset(60f, 60f)) }
            rule.mainClock.advanceTimeBy(300)
            assertEquals("$r: pressed again", 1, pressedRipples().size)
            rule.onNodeWithTag("host").performTouchInput { cancel() }
            rule.mainClock.advanceTimeBy(300)
            assertEquals("$r: cleared on cancel", 0, pressedRipples().size)
        }
    }

    @Test fun theRippleIsPragmasBoundedWhiteMaterialRipple() {
        // ripple() builds equal factories for equal arguments, so this pins bounded = true and Color.White.
        assertEquals(androidx.compose.material3.ripple(bounded = true, color = Color.White), consentRipple())
        assertNotEquals("unbounded is not the spec", androidx.compose.material3.ripple(bounded = false, color = Color.White), consentRipple())
        assertNotEquals("not the theme colour", androidx.compose.material3.ripple(bounded = true), consentRipple())
        assertEquals("the frame is the 12 dp rounded rect", androidx.compose.foundation.shape.RoundedCornerShape(12.dp), ConsentTileShape)
    }

    /** Paints solid white over its whole layer while the source says pressed, so a pixel capture shows the layer's clip. */
    private class PaintWhileDown : androidx.compose.foundation.IndicationNodeFactory {
        override fun create(interactionSource: androidx.compose.foundation.interaction.InteractionSource): androidx.compose.ui.node.DelegatableNode =
            object : androidx.compose.ui.Modifier.Node(), androidx.compose.ui.node.DrawModifierNode {
                var down = false
                override fun onAttach() {
                    coroutineScope.launch {
                        interactionSource.interactions.collect {
                            when (it) { is PressInteraction.Press -> down = true; is PressInteraction.Release, is PressInteraction.Cancel -> down = false; else -> Unit }
                            invalidateDraw()
                        }
                    }
                }
                override fun androidx.compose.ui.graphics.drawscope.ContentDrawScope.draw() {
                    drawContent()
                    if (down) drawRect(Color.White)
                }
            }
        override fun equals(other: Any?) = other is PaintWhileDown
        override fun hashCode() = 1
    }

    @Test fun thePressLayerIsClippedToTheTwelveDpFrameInsideTheTwoDpPadding() {
        rule.setContent {
            Box(Modifier.size(120.dp).background(Color.Black).testTag("host")) {
                ConsentTile(tile(ConsentUi.Reason.NeedsOk), onReview = {}, onLongPress = {}, modifier = Modifier.testTag("tile"), pressIndication = PaintWhileDown())
            }
        }
        rule.waitForIdle()
        rule.onNodeWithTag("host").performTouchInput { down(Offset(60f, 60f)) }
        rule.waitForIdle()
        val px = pixels()
        // Inside the frame, clear of the shield and the text: fully painted by the layer.
        assertEquals("the layer fills the frame", 1f, px[6, 60].red, 0.02f)
        assertEquals("up to the frame's right edge", 1f, px[112, 60].red, 0.02f)
        // Never in the 2 dp outer padding, on any side.
        assertEquals("left padding", 0f, px[0, 60].red, 0.01f)
        assertEquals("top padding", 0f, px[60, 0].red, 0.01f)
        assertEquals("right padding", 0f, px[119, 60].red, 0.01f)
        assertEquals("bottom padding", 0f, px[60, 119].red, 0.01f)
        // Rounded to 12 dp: the corner of the frame is not painted.
        assertEquals("top-left corner", 0f, px[3, 3].red, 0.01f)
        assertEquals("bottom-right corner", 0f, px[116, 116].red, 0.01f)
        // But a point on the curve's inside (about 3.5 dp in along the diagonal) is.
        assertEquals("just inside the curve", 1f, px[8, 8].red, 0.02f)
        rule.onNodeWithTag("host").performTouchInput { up() }
        rule.waitForIdle()
        assertEquals("cleared on release", 0.12f, pixels()[6, 60].red, 0.02f)
    }

    // ---- what stays as it was: focus ring, Enter key, TalkBack node ----

    private fun SemanticsNodeInteraction.requestFocus() {
        rule.runOnIdle { fetchSemanticsNode().config[SemanticsActions.RequestFocus].action!!.invoke() }
    }

    @Test fun theFocusRingStillDrawsAndStaysOnTopOfThePress() {
        show(ConsentUi.Reason.NeedsOk)
                // The ring is 2 dp of white inside a 1 dp dark outline, so a point 4 dp in from the host's left edge (the tile starts at 2 dp) is white.
        val x = 4; val y = 60
        val plain = pixels()[x, y].red
        assertTrue("no ring before focus: $plain", plain < 0.5f)
        rule.onNodeWithTag("tile").requestFocus()
        rule.mainClock.advanceTimeBy(200)
        assertEquals("the focus ring is drawn", 1f, pixels()[x, y].red, 0.02f)
        rule.onNodeWithTag("host").performTouchInput { down(Offset(60f, 60f)) }
        rule.mainClock.advanceTimeBy(400)
        assertEquals("the ring is not covered by the ripple", 1f, pixels()[x, y].red, 0.02f)
    }

    @Test fun enterStillOpensReviewOnKeyUpAndNeverPressesTheRipple() {
        val p = show(ConsentUi.Reason.NeedsOk)
        rule.onNodeWithTag("tile").requestFocus()
        rule.onNodeWithTag("tile").performKeyInput { pressKey(Key.Enter) }
        rule.waitForIdle()
        assertEquals(1, p.reviews)
        assertEquals("the keyboard has the focus ring, not the touch ripple", emptyList<String>(), p.kinds)
    }

    @Test fun theOneTalkBackNodeIsUnchangedInEveryState() {
        for (r in states) {
            show(r)
            val n = rule.onNodeWithTag("tile").fetchSemanticsNode()
            val said = n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ")
            assertNotNull("$r: has its spoken name", said)
            assertTrue("$r: names the card: $said", said!!.startsWith("Needs OK"))
            assertEquals("$r: Review is the click label", "Review", n.config[SemanticsActions.OnClick].label)
            assertNotNull("$r: long click", n.config.getOrNull(SemanticsActions.OnLongClick))
            assertEquals("$r: custom actions start with Review", "Review", n.config[SemanticsActions.CustomActions].first().label)
            assertTrue("$r: focusable", n.config.contains(SemanticsActions.RequestFocus))
            assertTrue("$r: the overlay and content are not separate stops", n.children.isEmpty())
        }
    }
}
