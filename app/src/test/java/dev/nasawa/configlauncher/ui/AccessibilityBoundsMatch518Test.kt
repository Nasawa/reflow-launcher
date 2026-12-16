package dev.nasawa.configlauncher.ui

import android.view.View
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * #518 (Grace's nits): the bounds match that finds a holder's semantics node again. The content is in a dialog, so the
 * Compose root is away from the window origin and a dropped root offset shows. No real clock.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class AccessibilityBoundsMatch518Test {
    @get:Rule val rule = createComposeRule()
    private var dialogView: View? = null

    private fun inDialog(content: @Composable () -> Unit) {
        rule.setContent {
            MaterialTheme {
                Dialog(onDismissRequest = {}, properties = DialogProperties(usePlatformDefaultWidth = false)) {
                    dialogView = LocalView.current
                    content()
                }
            }
        }
        rule.waitForIdle()
        val loc = IntArray(2).also { dialogView!!.getLocationInWindow(it) }
        assertTrue("the dialog's root is away from the window origin (" + loc[0] + "," + loc[1] + ")", loc[0] != 0 || loc[1] != 0)
    }

    private fun idOf(h: SemanticsIdHolder) = semanticsIdOf(h)

    /** The card shape: a traversal group, the card's stop (clearAndSetSemantics) and a plain layout inside, all the same size. */
    @Test fun theCardsStopIsFoundAmongItsThreeSameBoundsNodes() {
        val holder = SemanticsIdHolder()
        inDialog {
            Box(Modifier.offset(20.dp, 30.dp).size(160.dp, 120.dp).semantics { isTraversalGroup = true }) {
                Box(Modifier.size(160.dp, 120.dp).semanticsId(holder).semantics(mergeDescendants = false) { }) {
                    Box(Modifier.size(160.dp, 120.dp).clearAndSetSemantics { contentDescription = "Agent usage, widget" })
                }
            }
        }
        val id = idOf(holder)
        assertTrue("found", id >= 0)
        val p = dialogView!!.accessibilityNodeProvider!!
        val label = p.createAccessibilityNodeInfo(id)?.contentDescription?.toString()
        assertEquals("the stop, not the wrapper or the group", "Agent usage, widget", label)
    }

    /** Two stops with identical bounds: the first in tree order wins (documented), deterministically. */
    @Test fun twoStopsWithIdenticalBoundsPickTheFirstInTreeOrder() {
        val holder = SemanticsIdHolder()
        inDialog {
            Box(Modifier.offset(10.dp, 10.dp).size(100.dp).semanticsId(holder)) {
                Box(Modifier.size(100.dp).clearAndSetSemantics { contentDescription = "first stop" })
                Box(Modifier.size(100.dp).clearAndSetSemantics { contentDescription = "second stop" })
            }
        }
        val id = idOf(holder)
        val p = dialogView!!.accessibilityNodeProvider!!
        assertEquals("first stop", p.createAccessibilityNodeInfo(id)?.contentDescription?.toString())
    }

    /** A button under 48 dp: the modifier's layout is the touch target, matched through the touch bounds. */
    @Test fun aButtonUnderTheMinimumTouchTargetIsFoundThroughItsTouchBounds() {
        val holder = SemanticsIdHolder()
        inDialog {
            Column(Modifier.offset(12.dp, 16.dp).padding(horizontal = 12.dp)) {
                Box(Modifier.size(48.dp, 48.dp).semanticsId(holder), contentAlignment = androidx.compose.ui.Alignment.Center) {
                    Box(Modifier.size(48.dp, 30.dp).clickable { }.clearAndSetSemantics { contentDescription = "Apps" })
                }
                Box(Modifier.size(48.dp, 30.dp).clearAndSetSemantics { contentDescription = "Other" })
            }
        }
        val id = idOf(holder)
        assertTrue("found through the touch bounds", id >= 0)
        val p = dialogView!!.accessibilityNodeProvider!!
        val info = p.createAccessibilityNodeInfo(id)
        val label = info?.contentDescription?.toString() ?: info?.text?.toString()
        assertNotEquals("Other", label)
    }

    /**
     * A merging parent hides its children from the merged tree. The holder is on a child that fills only part of the parent,
     * so only the unmerged tree lists a node with the holder's bounds.
     */
    @Test fun aChildHiddenByAMergingParentIsFoundInTheUnmergedTree() {
        val holder = SemanticsIdHolder()
        inDialog {
            Column(Modifier.offset(14.dp, 18.dp).size(120.dp, 100.dp).semantics(mergeDescendants = true) { }) {
                Box(Modifier.size(120.dp, 40.dp).semanticsId(holder).clearAndSetSemantics { contentDescription = "hidden child" })
                Box(Modifier.size(120.dp, 40.dp).clearAndSetSemantics { contentDescription = "other child" })
            }
        }
        val id = idOf(holder)
        assertTrue("found in the unmerged tree", id >= 0)
    }

    /** The only node with the holder's bounds is half a pixel off: still found, within the 1 px tolerance. */
    @Test fun aNodeHalfAPixelOffIsStillFound() {
        val holder = SemanticsIdHolder()
        inDialog {
            Box(Modifier.offset(10.dp, 10.dp).size(100.dp).semanticsId(holder)) {
                Box(
                    Modifier.size(100.dp)
                        .graphicsLayer { translationX = 0.5f; translationY = 0.5f }
                        .clearAndSetSemantics { contentDescription = "half pixel off" },
                )
            }
        }
        val id = idOf(holder)
        assertTrue("found within the 1 px tolerance", id >= 0)
        val p = dialogView!!.accessibilityNodeProvider!!
        assertEquals("half pixel off", p.createAccessibilityNodeInfo(id)?.contentDescription?.toString())
    }

    /**
     * Grace #521 nit 2: a stop half a pixel off comes before the exact stop in tree order. The exact match wins, so the
     * answer does not depend on which near-miss happens to come first.
     */
    @Test fun anExactMatchWinsOverAnEarlierStopHalfAPixelOff() {
        val holder = SemanticsIdHolder()
        inDialog {
            Box(Modifier.offset(10.dp, 10.dp).size(100.dp).semanticsId(holder)) {
                Box(
                    Modifier.size(100.dp)
                        .graphicsLayer { translationX = 0.5f }
                        .clearAndSetSemantics { contentDescription = "near miss" },
                )
                Box(Modifier.size(100.dp).clearAndSetSemantics { contentDescription = "exact stop" })
            }
        }
        val id = idOf(holder)
        val p = dialogView!!.accessibilityNodeProvider!!
        assertEquals("exact stop", p.createAccessibilityNodeInfo(id)?.contentDescription?.toString())
    }
}
