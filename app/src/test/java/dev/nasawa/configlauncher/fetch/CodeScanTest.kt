package dev.nasawa.configlauncher.fetch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Self-test of [CodeScan]: the scan tests only mean something if a banned word is still seen after a `//` that is inside a string. */
class CodeScanTest {
    private fun code(vararg lines: String) = CodeScan().let { s -> lines.map { s.code(it) } }

    @Test fun aBannedWordAfterAUrlInAStringOnTheSameLineIsStillSeen() {
        val c = code("""val u = "https://example.com/a"; val m = WorkManager.getInstance()""").single()
        assertTrue(c, "WorkManager" in c)
        assertTrue("AlarmManager" in code("""foo("http://a", "http://b"); AlarmManager()""").single())
    }

    @Test fun aRealCommentIsStillCutOffAndItsWordsAreNotSeen() {
        assertFalse("WorkManager" in code("val x = 1 // WorkManager is not used").single())
        assertFalse("WorkManager" in code("""val u = "https://example.com" // never WorkManager""").single())
        assertEquals("""val u = "https://example.com" """, code("""val u = "https://example.com" // never WorkManager""").single())
    }

    @Test fun escapedQuotesRawStringsAndCharLiteralsDoNotConfuseIt() {
        assertTrue("JobScheduler" in code("""val a = "say \"hi\" // not a comment"; JobScheduler()""").single())
        assertTrue("JobScheduler" in code("val a = \"\"\"x // y\"\"\"; JobScheduler()").single())
        assertFalse("JobScheduler" in code("val q = '\"' // JobScheduler").single())
        assertTrue("JobScheduler" in code("val s = '/'; val t = \"//\"; JobScheduler()").single())
        assertFalse("JobScheduler" in code("val s = '/' // JobScheduler").single())
    }

    @Test fun aRawStringThatRunsOverSeveralLinesKeepsItsSlashesAsText() {
        val c = code("val t = \"\"\"", "see http://example.com and WorkManager", "\"\"\"; // done")
        assertTrue("WorkManager" in c[1])
        assertEquals("\"\"\"; ", c[2])
    }
}
