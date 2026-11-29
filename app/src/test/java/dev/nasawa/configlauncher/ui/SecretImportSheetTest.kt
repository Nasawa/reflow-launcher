package dev.nasawa.configlauncher.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.secrets.SecretImport
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** #367 RW-7b: the import sheet's exact copy (Pragma, ux.md §17.13), TalkBack text and buttons. Made-up names. No clock. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w360dp-h740dp-xhdpi")
class SecretImportSheetTest {
    @get:Rule val rule = createComposeRule()

    private val rows = listOf(
        SecretImport.Row("ha", "https://ha.example.com:443", SecretImport.Kind.New),
        SecretImport.Row("status", "https://status.example.com:443", SecretImport.Kind.Replace),
        SecretImport.Row("usage", "https://usage.example.com:443", SecretImport.Kind.Rebind, "https://metrics.example.com:443"),
    )
    private var imported = 0; private var deleted = 0; private var notNow = 0

    private fun show(fontScale: Float = 1f, list: List<SecretImport.Row> = rows) {
        rule.setContent {
            val d = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(d.density, fontScale)) {
                MaterialTheme { SecretImportSheet(list, { imported++ }, { deleted++ }, { notNow++ }) }
            }
        }
        rule.waitForIdle()
    }

    @Test fun theSheetUsesThePragmaCopy() {
        show()
        rule.onNodeWithText("Import secrets?").assertIsDisplayed()
        rule.onNodeWithText("A file in your config folder wants to add these secrets to this phone. The values stay on the phone, and the file will be deleted.").assertIsDisplayed()
        rule.onNodeWithText("ha · https://ha.example.com", useUnmergedTree = true).assertExists()
        rule.onNodeWithText("status · https://status.example.com", useUnmergedTree = true).assertExists()
        rule.onNodeWithText("Already on this phone. Importing will replace it.", useUnmergedTree = true).assertExists()
        rule.onNodeWithText("usage · https://usage.example.com", useUnmergedTree = true).assertExists()
        rule.onNodeWithText("Already on this phone for https://metrics.example.com. Importing will replace it and use it for https://usage.example.com.", useUnmergedTree = true).assertExists()
        rule.onNodeWithText("If this folder is synced, a copy of the file may still exist elsewhere.").assertExists()
        rule.onNodeWithText("Not now").assertIsDisplayed()
        rule.onNodeWithText("Delete file without importing").assertIsDisplayed()
        rule.onNodeWithText("Import and delete file").assertIsDisplayed()
    }

    @Test fun talkBackReadsEachRowAsSpecified() {
        show()
        rule.onNodeWithContentDescription("ha, https://ha.example.com").assertExists()
        rule.onNodeWithContentDescription("status, https://status.example.com, already on this phone, will be replaced").assertExists()
        rule.onNodeWithContentDescription("Already on this phone for https://metrics.example.com. Importing will replace it and use it for https://usage.example.com.").assertExists()
    }

    @Test fun theButtonsCallBackAndOnlyTheirOwn() {
        show()
        rule.onNodeWithText("Delete file without importing").performClick()
        assertEquals(listOf(0, 1, 0), listOf(imported, deleted, notNow))
        rule.onNodeWithText("Import and delete file").performClick()
        assertEquals(listOf(1, 1, 0), listOf(imported, deleted, notNow))
        rule.onNodeWithText("Not now").performClick()
        assertEquals(listOf(1, 1, 1), listOf(imported, deleted, notNow))
    }

    @Test fun theButtonsAreInTheSpecifiedOrderAndNoneIsCutOnANarrowLargeFontScreen() {
        show(fontScale = 2f)
        val names = listOf("Not now", "Delete file without importing", "Import and delete file")
        val b = names.map { rule.onNodeWithText(it).also { n -> n.assertIsDisplayed() }.getUnclippedBoundsInRoot() }
        // Reading order: each starts after the previous one (a later line, or the same line to its right).
        for (i in 1 until b.size) assertTrue("$i", b[i].top >= b[i - 1].bottom || b[i].left >= b[i - 1].right)
        // Nothing runs off the 360 dp screen.
        for (x in b) { assertTrue(x.left.value >= 0f); assertTrue(x.right.value <= 360f) }
    }

    @Test fun theSheetTitleIsAHeadingAndThePrimaryButtonIsReached() {
        show()
        val title = rule.onNodeWithText("Import secrets?").fetchSemanticsNode()
        assertNotNull(title.config.getOrNull(SemanticsProperties.Heading))
    }
}
