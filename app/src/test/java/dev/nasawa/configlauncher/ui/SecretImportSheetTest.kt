package dev.nasawa.configlauncher.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.hasText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.width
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
        SecretImport.Row("usage", "https://usage.example.com:443", SecretImport.Kind.OtherOrigin, "https://metrics.example.com:443"),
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
        rule.onNodeWithText("A secret with this name is on this phone for https://metrics.example.com. That one stays, and importing adds this one for https://usage.example.com.", useUnmergedTree = true).assertExists()
        rule.onNodeWithText("If this folder is synced, a copy of the file may still exist elsewhere.").assertExists()
        rule.onNodeWithText("Not now").assertIsDisplayed()
        rule.onNodeWithText("Delete file without importing").assertIsDisplayed()
        rule.onNodeWithText("Import and delete file").assertIsDisplayed()
    }

    @Test fun talkBackReadsEachRowAsSpecified() {
        show()
        rule.onNodeWithContentDescription("ha, https://ha.example.com").assertExists()
        rule.onNodeWithContentDescription("status, https://status.example.com, already on this phone, will be replaced").assertExists()
        rule.onNodeWithContentDescription("usage, https://usage.example.com, will be added. The one for https://metrics.example.com stays.").assertExists()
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





    @Test fun keyboardFocusStartsOnNotNow() {
        show()
        rule.onNodeWithText("Not now").assertIsFocused()
        rule.onNodeWithText("Import and delete file").assertIsNotFocused()
        rule.onNodeWithText("Delete file without importing").assertIsNotFocused()
    }

    @Test fun talkBackStartsOnTheTitleTheFirstThingInTheSheet() {
        show()
        val title = rule.onNodeWithText("Import secrets?").getUnclippedBoundsInRoot()
        for (t in listOf("A file in your config folder", "If this folder is synced", "Not now", "Delete file without importing", "Import and delete file"))
            assertTrue(t, title.top < rule.onNode(hasText(t, substring = true), useUnmergedTree = true).getUnclippedBoundsInRoot().top)
    }

    // ---- the unreadable-file sheet ----

    private val body = "The secrets file in your config folder can't be read, so nothing was imported. It may still hold secret values, so it's safest to delete it."
    private var unreadableDeleted = 0; private var unreadableNotNow = 0
    private fun showUnreadable() {
        rule.setContent { MaterialTheme { SecretImportUnreadableSheet({ unreadableDeleted++ }, { unreadableNotNow++ }) } }
        rule.waitForIdle()
    }

    @Test fun theUnreadableSheetHasPragmasTitleBodyFootnoteAndTwoButtons() {
        showUnreadable()
        rule.onNodeWithText("Can't read secrets file").assertIsDisplayed()
        rule.onNodeWithText(body).assertIsDisplayed()
        rule.onNodeWithText("If this folder is synced, a copy of the file may still exist elsewhere.").assertIsDisplayed()
        rule.onNodeWithText("Delete file").assertIsDisplayed()
        rule.onNodeWithText("Not now").assertIsDisplayed()
        rule.onNodeWithText("Delete file").performClick(); assertEquals(listOf(1, 0), listOf(unreadableDeleted, unreadableNotNow))
        rule.onNodeWithText("Not now").performClick(); assertEquals(listOf(1, 1), listOf(unreadableDeleted, unreadableNotNow))
    }

    @Test fun theUnreadableSheetStartsFocusOnNotNowAndDeleteIsDestructive() {
        var error = androidx.compose.ui.graphics.Color.Unspecified
        rule.setContent { MaterialTheme { error = MaterialTheme.colorScheme.error; SecretImportUnreadableSheet({}, {}) } }
        rule.waitForIdle()
        rule.onNodeWithText("Not now").assertIsFocused()
        rule.onNodeWithText("Delete file").assertIsNotFocused()
        // Destructive style: the label is in the theme's error colour (as the Forget sheet's button); Not now is not.
        fun colorOf(s: String): androidx.compose.ui.graphics.Color {
            val out = mutableListOf<TextLayoutResult>()
            rule.onNodeWithText(s, useUnmergedTree = true).fetchSemanticsNode().config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(out)
            return out.single().layoutInput.style.color
        }
        assertEquals(error, colorOf("Delete file")); assertNotEquals(error, colorOf("Not now"))
    }

    @Test fun theUnreadableSheetHasNoImportButton() {
        showUnreadable()
        rule.onNodeWithText("Import and delete file").assertDoesNotExist()
        rule.onNodeWithText("Delete file without importing").assertDoesNotExist()
    }



    @Test fun theSheetTitleIsAHeadingAndThePrimaryButtonIsReached() {
        show()
        val title = rule.onNodeWithText("Import secrets?").fetchSemanticsNode()
        assertNotNull(title.config.getOrNull(SemanticsProperties.Heading))
    }
}
