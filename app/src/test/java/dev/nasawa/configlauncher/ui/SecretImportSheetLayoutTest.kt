package dev.nasawa.configlauncher.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.width
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.secrets.SecretImport
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * #367 RW-7b, Pragma's layout rule for the import sheets' buttons: one row if it fits, else stacked full width (primary first,
 * Not now last), and no label ever wraps. Native graphics, so the labels have real font widths (the default mode measures every
 * character as one pixel, which would let anything fit). No clock.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h740dp-xhdpi")
class SecretImportSheetLayoutTest {
    @get:Rule val rule = createComposeRule()

    private val rows = listOf(
        SecretImport.Row("ha", "https://ha.example.com:443", SecretImport.Kind.New),
        SecretImport.Row("usage", "https://usage.example.com:443", SecretImport.Kind.OtherOrigin, "https://metrics.example.com:443"),
    )

    private fun show(fontScale: Float = 1f) {
        rule.setContent {
            val d = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(d.density, fontScale)) { MaterialTheme { SecretImportSheet(rows, {}, {}, {}) } }
        }
        rule.waitForIdle()
    }

    private fun showUnreadable(fontScale: Float = 1f) {
        rule.setContent {
            val d = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(d.density, fontScale)) { MaterialTheme { SecretImportUnreadableSheet({}, {}) } }
        }
        rule.waitForIdle()
    }

    private val names = listOf("Not now", "Delete file without importing", "Import and delete file")

    /** True when the label sits on one line (never split across lines). */
    private fun oneLine(text: String): Boolean {
        val node = rule.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode()
        val out = mutableListOf<TextLayoutResult>()
        node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(out)
        return out.isNotEmpty() && out.all { it.lineCount == 1 && !it.isLineEllipsized(0) }
    }

    @Config(sdk = [35], qualifiers = "w700dp-h740dp-xhdpi")
    @Test fun whenTheyFitTheButtonsShareOneRowInSpecOrder() {
        show()
        val b = names.map { rule.onNodeWithText(it).also { n -> n.assertIsDisplayed() }.getUnclippedBoundsInRoot() }
        assertTrue(b[0].top == b[1].top && b[1].top == b[2].top)                         // one row
        assertTrue(b[0].right <= b[1].left && b[1].right <= b[2].left)                  // Not now, Delete, Import
        names.forEach { assertTrue(it, oneLine(it)) }
    }

    @Test fun onANarrowScreenTheyStackFullWidthPrimaryFirstAndNoLabelIsSplit() {
        show()   // 360 dp: the three labels don't fit on one row
        val b = listOf(names[2], names[1], names[0]).map { rule.onNodeWithText(it).also { n -> n.assertIsDisplayed() }.getUnclippedBoundsInRoot() }
        // One per line, top to bottom: Import and delete file, Delete file without importing, Not now.
        assertTrue(b[0].bottom <= b[1].top && b[1].bottom <= b[2].top)
        // Full width: the same left edge and width for all three, and nothing runs off the screen.
        assertTrue(b.all { it.left == b[0].left && it.width == b[0].width })
        assertTrue(b[0].left.value >= 0f && b[0].right.value <= 360f)
        // No label wraps.
        names.forEach { assertTrue(it, oneLine(it)) }
    }

    @Config(sdk = [35], qualifiers = "w480dp-h740dp-xhdpi")
    @Test fun neverPartOnARowAndPartStackedEvenWhenTwoWouldFit() {
        show()
        val b = names.map { rule.onNodeWithText(it).getUnclippedBoundsInRoot() }
        assertTrue(b[0].top != b[1].top && b[1].top != b[2].top && b[0].top != b[2].top)
    }

    @Config(sdk = [35], qualifiers = "w200dp-h740dp-xhdpi")
    @Test fun theUnreadableSheetStacksDeleteFirstThenNotNowOnANarrowScreen() {
        showUnreadable()
        val d = rule.onNodeWithText("Delete file").getUnclippedBoundsInRoot(); val n = rule.onNodeWithText("Not now").getUnclippedBoundsInRoot()
        assertTrue(d.bottom <= n.top); assertEquals(d.left, n.left); assertEquals(d.width, n.width)
        assertTrue(oneLine("Delete file") && oneLine("Not now"))
    }

    @Config(sdk = [35], qualifiers = "w700dp-h740dp-xhdpi")
    @Test fun theUnreadableSheetSharesARowWhenItFits() {
        showUnreadable()
        val n = rule.onNodeWithText("Not now").getUnclippedBoundsInRoot(); val d = rule.onNodeWithText("Delete file").getUnclippedBoundsInRoot()
        assertEquals(n.top, d.top); assertTrue(n.right <= d.left)                 // Not now, then Delete file
    }
}
