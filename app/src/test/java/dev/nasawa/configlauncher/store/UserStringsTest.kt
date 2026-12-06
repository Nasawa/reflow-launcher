package dev.nasawa.configlauncher.store

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.R
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

/** docs/ux.md §10: user-facing text lives in strings.xml; exact copy is unchanged by the move. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class UserStringsTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val res = app.resources

    @Test fun noticesResolveToTheSameCopy() {
        assertEquals("File changed again, Undo cancelled.", Msg(R.string.undo_cancelled).resolve(app))
        assertEquals("Couldn't update the backup copy (phone storage full).", Msg(R.string.backup_failed).resolve(app))
        assertEquals("Couldn't back up the folder's launcher.json: read-only", Msg(R.string.folder_backup_failed, "read-only").resolve(app))
        assertEquals("Couldn't read that folder: gone", Msg(R.string.folder_read_failed, "gone").resolve(app))
        assertEquals("launcher.json in that folder has problems, so it wasn't used.", Msg(R.string.folder_invalid).resolve(app))
        assertEquals("Couldn't move your layout: x", Msg(R.string.move_failed, "x").resolve(app))
        assertEquals("Backups can't be kept here because the storage app hides .configlauncher. To fix it, choose the folder again from internal storage.",
            Msg(R.string.folder_hidden_notice).resolve(app)) // #251
        assertEquals("Can't save AGENTS.md: the storage app hides the one already in this folder. To fix it, choose the folder again from internal storage.",
            Msg(R.string.folder_hidden_notice_file, "AGENTS.md").resolve(app))
        assertEquals("Can't replace AGENTS.md because the storage app hides .configlauncher. To fix it, choose the folder again from internal storage.",
            Msg(R.string.agent_docs_replace_hidden).resolve(app)) // #262
        assertEquals("Can't replace AGENTS.md because a backup of your edits couldn't be saved. Your file wasn't changed.",
            Msg(R.string.agent_docs_replace_failed).resolve(app))
        assertEquals("Your broken launcher.json was saved to .configlauncher/broken/.", Msg(R.string.broken_saved_folder).resolve(app))
        assertEquals("Turn on \"Include work apps in config\" to use this.", res.getString(R.string.work_disabled))
        assertEquals("No apps match \"cal\".", res.getString(R.string.search_no_match, "cal"))
    }

    @Test fun bannersAndPlurals() {
        // #313 Pragma (#330 nit): the home menu's cards-review item; the picker item keeps `Widgets`.
        assertEquals("Review cards · 1", res.getQuantityString(R.plurals.menu_widgets_review, 1, 1))
        assertEquals("Review cards · 3", res.getQuantityString(R.plurals.menu_widgets_review, 3, 3))
        assertEquals("Widgets", res.getString(R.string.action_widgets))
        // #329 ux.md §4.2: `+ Page`, read as `Add page`.
        assertEquals("+ Page", res.getString(R.string.edit_add_page))
        assertEquals("Add page", res.getString(R.string.edit_add_page_a11y))
        assertEquals("launcher.json has 1 problem. Showing the last working layout.", res.getQuantityString(R.plurals.b2_invalid, 1, 1))
        assertEquals("launcher.json has 3 problems. Showing the last working layout.", res.getQuantityString(R.plurals.b2_invalid, 3, 3))
        assertEquals("Line 12, column 7: bad", res.getString(R.string.error_at, 12, 7, "bad"))   // §10 wording
        assertEquals("launcher.json changed while you were editing (1 change).", res.getQuantityString(R.plurals.b6_conflict, 1, 1))
        assertEquals("It has 1 page and 2 items. If you replace it, the folder's file is first copied to .configlauncher/backup/.",
            res.getString(R.string.move_valid, res.getQuantityString(R.plurals.move_pages, 1, 1), res.getQuantityString(R.plurals.move_items, 2, 2)))
    }

    @Test fun b5TitlesIncludingWriterRefusal() {   // HC-8b exact copy
        assertEquals("Couldn't save your change.", Issue.SaveFailed.of(IOException("disk")).title.resolve(app))
        assertEquals("Couldn't save your change: launcher.json would be over 2 MB.", Issue.SaveFailed.of(TooLargeException(2)).title.resolve(app))
        assertEquals("Couldn't undo.", Issue.SaveFailed.of(IOException("x"), R.string.b5_undo_failed).title.resolve(app))
        assertEquals("disk", Issue.SaveFailed.of(IOException("disk")).details.single())
    }

    /** Guard: no English literals passed to Text()/toast() in UI code. */
    @Test fun noHardCodedUiText() {
        val dir = listOf("src/main/java/dev/nasawa/configlauncher/ui", "app/src/main/java/dev/nasawa/configlauncher/ui").map(::File).first { it.isDirectory }
        val bad = Regex("""\b(Text|toast)\(\s*"[^"]*[A-Za-z]{2}""")
        val hits = dir.listFiles()!!.filter { it.extension == "kt" }.flatMap { f ->
            f.readLines().mapIndexedNotNull { i, l -> if (bad.containsMatchIn(l.replace(Regex("""\$\{[^}]*\}|\$\w+"""), ""))) "${f.name}:${i + 1}: ${l.trim()}" else null }
        }
        assertEquals(emptyList<String>(), hits)
    }
}
