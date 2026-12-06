package dev.nasawa.configlauncher.store

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.R
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.IOException

/**
 * Grace's #441 note, on top of #438: with an Arabic device locale and no `values-ar`, the merge snackbar's counts and the
 * `launcher.json would be over N MB` banner are written in Latin digits (the resolved English resource, #431), not `٢`.
 * The exact Latin text is asserted, so a call site that went back to `getQuantityString` / `getString` fails.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "ar-ldrtl-w320dp-h711dp-xhdpi")
class ArabicStoreDigitsTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val copy = MergeCopy(app)

    @Test fun theDeviceReallyFormatsArabicIndicDigits() {
        // The premise: formatting through the device's resources gives Arabic-Indic digits, so the tests below can fail.
        assertEquals("Kept \u0662 changes", String.format(app.resources.configuration.locales[0], "Kept %d changes", 2))
    }

    @Test fun mergeCountsAreLatin() {
        assertEquals("Layout updated from launcher.json. Kept your 2 changes.", copy.text(MergeNotice(2, 0, undo = true)))
        assertEquals("Layout updated from launcher.json. Kept 2 changes, skipped 3.", copy.text(MergeNotice(2, 3, undo = true)))
        assertEquals(false, copy.text(MergeNotice(2, 3, undo = true)).any { it in '\u0660'..'\u0669' })
        assertEquals(false, copy.text(MergeNotice(0, 3, undo = false)).any { it in '\u0660'..'\u0669' })
    }

    @Test fun mergeSpokenCountsAreLatin() {
        val said = copy.spoken(MergeNotice(2, 3, undo = true))
        assertEquals(false, said.any { it in '\u0660'..'\u0669' })
        assertEquals(true, said.contains("2") && said.contains("3"))
    }

    @Test fun theTooLargeBannerSaysTheLimitInLatinDigits() {
        assertEquals("Couldn't save your change: launcher.json would be over 12 MB.", Issue.SaveFailed.of(TooLargeException(12)).title.resolve(app))
        assertEquals("Couldn't save your change: launcher.json would be over 12 MB.", Msg(R.string.b5_too_large, 12).resolve(app))
        assertEquals("Couldn't save your change.", Issue.SaveFailed.of(IOException("disk")).title.resolve(app))
    }
}
