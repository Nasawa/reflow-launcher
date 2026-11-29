package dev.nasawa.configlauncher.secrets

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** #366 RW-7: what the entry flow does with a typed value (reflow-widgets.md §6.1). No UI, no clock. */
class SecretEntryTest {
    @get:Rule val tmp = TemporaryFolder()
    private val cipher = TestCipher()
    private val store by lazy { SecretStore(File(tmp.root, "secrets"), cipher) }
    private val req = SecretEntry.Request("ha", "https://ha.example.com:443", "Example Co", SecretEntry.Reason.Missing)

    @Test fun theDefaultPortIsNotShown() {
        assertEquals("https://ha.example.com", SecretEntry.displayOrigin("https://ha.example.com:443"))
        assertEquals("http://ha.lan", SecretEntry.displayOrigin("http://ha.lan:80"))
        assertEquals("https://ha.example.com:8443", SecretEntry.displayOrigin("https://ha.example.com:8443"))
        assertEquals("http://ha.lan:8123", SecretEntry.displayOrigin("http://ha.lan:8123"))
        assertEquals("http://ha.lan:443", SecretEntry.displayOrigin("http://ha.lan:443"))   // 443 is only the default for https
        assertEquals("https://[::1]", SecretEntry.displayOrigin("https://[::1]:443"))
    }

    @Test fun savingStoresTheCleanedValueAndCloses() {
        assertEquals(SecretEntry.Next.Close, SecretEntry.save(store, req, "  zq9-marker-value\n"))
        assertEquals("zq9-marker-value", store.get("ha", "https://ha.example.com")?.reveal())
        assertEquals(SecretEntry.Next.Close, SecretEntry.save(store, req, "\tsecond-value \r\n"))
        assertEquals("second-value", store.get("ha", "https://ha.example.com")?.reveal())
    }

    @Test fun anEmptyFieldSavesNothingAndKeepsTheSheetOpen() {
        for (typed in listOf("", "   ", "\n\t"))
            assertEquals(SecretEntry.Next.ShowEmpty, SecretEntry.save(store, req, typed))
        assertEquals(emptyList<SecretStore.Ref>(), store.refs())
        store.put("ha", req.origin, "kept-value")
        assertEquals(SecretEntry.Next.ShowEmpty, SecretEntry.save(store, req, ""))
        assertEquals("kept-value", store.get("ha", req.origin)?.reveal())   // an empty Save never wipes the old value
    }

    @Test fun aControlCharacterOrATooLongValueNamesItsOwnProblemAndStoresNothing() {
        assertEquals(SecretEntry.Next.ShowControl, SecretEntry.save(store, req, "ab\ncd"))
        assertEquals(SecretEntry.Next.ShowControl, SecretEntry.save(store, req, "ab\r\nX-Evil: 1"))
        assertEquals(SecretEntry.Next.ShowControl, SecretEntry.save(store, req, "ab\u0000cd"))
        assertEquals(SecretEntry.Next.ShowTooLong, SecretEntry.save(store, req, "x".repeat(SECRET_VALUE_MAX_BYTES + 1)))
        assertEquals(emptyList<SecretStore.Ref>(), store.refs())
    }

    @Test fun oneErrorAtATimeEmptyThenTooLongThenControl() {
        // Too long wins over a control character, wherever the control character is, and the cap counts the trimmed value.
        assertEquals(SecretEntry.Next.ShowTooLong, SecretEntry.save(store, req, "a".repeat(SECRET_VALUE_MAX_BYTES) + "\u0001"))
        assertEquals(SecretEntry.Next.ShowTooLong, SecretEntry.save(store, req, "\u0001" + "a".repeat(SECRET_VALUE_MAX_BYTES)))
        assertEquals(SecretEntry.Next.ShowTooLong, SecretEntry.save(store, req, "a\nb" + "é".repeat(2048)))
        assertEquals(SecretEntry.Next.ShowControl, SecretEntry.save(store, req, "a".repeat(SECRET_VALUE_MAX_BYTES - 1) + "\u0001"))   // exactly 4096 bytes: only the control character
        assertEquals(SecretEntry.Next.ShowEmpty, SecretEntry.save(store, req, "  \n  "))
        // Trimming comes first: 4096 bytes plus surrounding whitespace is not too long.
        assertEquals(SecretEntry.Next.Close, SecretEntry.save(store, req, "  \n" + "a".repeat(SECRET_VALUE_MAX_BYTES) + " \r\n"))
        assertEquals(SECRET_VALUE_MAX_BYTES, store.get("ha", req.origin)?.reveal()?.length)
    }

    @Test fun anUnpairedSurrogateShowsTheHiddenCharacterErrorAndStoresNothing() {
        assertEquals(SecretEntry.Next.ShowControl, SecretEntry.save(store, req, "ab\uD83Dcd"))
        assertEquals(SecretEntry.Next.ShowControl, SecretEntry.save(store, req, "\uDE00"))
        assertEquals(emptyList<SecretStore.Ref>(), store.refs())
        assertEquals(SecretEntry.Next.Close, SecretEntry.save(store, req, "ok\uD83D\uDE00"))
        assertEquals("ok\uD83D\uDE00", store.get("ha", req.origin)?.reveal())   // a proper pair round-trips
    }

    @Test fun theCapIsInUtf8BytesAt4096And4097() {
        assertEquals(SecretEntry.Next.ShowTooLong, SecretEntry.save(store, req, "é".repeat(2048) + "a"))      // 4097 bytes, 2049 characters
        assertEquals(SecretEntry.Next.ShowTooLong, SecretEntry.save(store, req, "\uD83D\uDE00".repeat(1024) + "a"))
        assertEquals(emptyList<SecretStore.Ref>(), store.refs())
        assertEquals(SecretEntry.Next.Close, SecretEntry.save(store, req, "é".repeat(2048)))                 // 4096 bytes: fits
        assertEquals("é".repeat(2048), store.get("ha", req.origin)?.reveal())
    }

    @Test fun aValueThatIsEmptyAfterTrimmingIsRefusedNotSaved() {
        store.put("ha", req.origin, "kept-value")
        assertEquals(SecretEntry.Next.ShowEmpty, SecretEntry.save(store, req, " \n\t "))
        assertEquals("kept-value", store.get("ha", req.origin)?.reveal())
    }

    @Test fun innerSpacesAreKeptAndEdgesTrimmed() {
        assertEquals(SecretEntry.Next.Close, SecretEntry.save(store, req, "  two words here \n"))
        assertEquals("two words here", store.get("ha", req.origin)?.reveal())
    }

    @Test fun aStoreFailureIsShownAndTheOldValueStays() {
        store.put("ha", req.origin, "kept-value")
        cipher.failSeal = true
        assertEquals(SecretEntry.Next.ShowFailed, SecretEntry.save(store, req, "new-value"))
        cipher.failSeal = false
        assertEquals("kept-value", store.get("ha", req.origin)?.reveal())
        assertEquals(SecretEntry.Next.ShowFailed, SecretEntry.save(store, req.copy(name = "Bad Name"), "v"))
    }

    @Test fun savingAfterARejectionClearsItAndFetchesCanResume() {
        store.put("ha", req.origin, "old-value"); store.markRejected("ha", req.origin)
        assertTrue(store.isRejected("ha", req.origin))
        val rejected = req.copy(reason = SecretEntry.Reason.Rejected)
        assertEquals(SecretEntry.Next.Close, SecretEntry.save(store, rejected, "new-value"))
        assertFalse(store.isRejected("ha", req.origin))
        assertEquals("new-value", store.get("ha", req.origin)?.reveal())
    }

    @Test fun forgetDeletesAndSaysWhetherThereWasOne() {
        store.put("ha", req.origin, "v")
        assertTrue(SecretEntry.forget(store, "ha", "https://ha.example.com"))
        assertFalse(SecretEntry.forget(store, "ha", "https://ha.example.com"))
        assertNull(store.get("ha", req.origin))
    }
}
