package dev.nasawa.configlauncher.secrets

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * #366 RW-7: the store's rules on the JVM, with a software cipher in place of the Keystore. Values here are made-up
 * markers, never a real credential. No clock is involved.
 */
class SecretStoreTest {
    @get:Rule val tmp = TemporaryFolder()
    private val cipher = TestCipher()
    private val dir by lazy { File(tmp.root, "secrets") }
    private val store by lazy { SecretStore(dir, cipher) }
    private val ha = "https://ha.example.com"
    private val marker = "zq9-marker-value-48151623"

    private fun files() = dir.listFiles().orEmpty().sortedBy { it.name }
    private fun allBytes() = files().joinToString("\n") { String(it.readBytes(), Charsets.ISO_8859_1) }

    // ---- keying and fail-closed lookups -------------------------------------------------------------------------

    @Test fun aValueRoundTripsAndEveryOriginSpellingFindsIt() {
        assertEquals(SecretStore.PutResult.Saved, store.put("ha", ha, marker))
        for (o in listOf(ha, "https://ha.example.com:443", "HTTPS://HA.EXAMPLE.COM/", "https://Ha.Example.Com:443/"))
            assertEquals(o, marker, store.get("ha", o)?.reveal())
        assertEquals(marker, store.getForUrl("ha", "https://ha.example.com/api/states/x?y=1")?.reveal())
    }

    @Test fun anotherOriginNeverGetsTheValue() {
        store.put("ha", ha, marker)
        for (o in listOf("http://ha.example.com", "https://ha.example.com:8443", "https://evil.example", "https://ha.example.com.evil.example",
            "https://sub.ha.example.com", "https://example.com", "http://ha.example.com:443"))
            assertNull(o, store.get("ha", o))
        // A request URL at another origin (a redirect hop, a lookalike host, userinfo tricks) finds nothing.
        for (u in listOf("https://evil.example/x", "http://ha.example.com/x", "https://ha.example.com@evil.example/x", "https://evil.example\\@ha.example.com/x",
            "https://ha.example.com:8443/x", "ftp://ha.example.com/x", "//ha.example.com/x", "/x"))
            assertNull(u, store.getForUrl("ha", u))
        // And the same name at another origin is a separate secret.
        store.put("ha", "https://other.example", "another-marker")
        assertEquals(marker, store.get("ha", ha)?.reveal())
        assertEquals("another-marker", store.get("ha", "https://other.example")?.reveal())
    }

    @Test fun anotherNameNeverGetsTheValue() {
        store.put("ha", ha, marker)
        assertNull(store.get("ha2", ha))
        assertNull(store.get("HA", ha))
        assertNull(store.get("h", ha))
    }

    @Test fun anIllegalKeyIsRefusedAndNeverStored() {
        for (n in listOf("", "Ha", "1a", "a b", "a_b", "-a", "a".repeat(33), "ha\n", "ha/../x"))
            assertEquals(n, SecretStore.PutResult.BadName, store.put(n, ha, marker))
        for (o in listOf("", "ha.example.com", "ftp://ha.example.com", "https://ha.example.com/path", "https://u@ha.example.com", "https://", "javascript:alert(1)"))
            assertEquals(o, SecretStore.PutResult.BadOrigin, store.put("ha", o, marker))
        assertEquals("a".repeat(32), "a".repeat(32).takeIf { store.put(it, ha, marker) == SecretStore.PutResult.Saved })
        assertEquals(1, files().size)
        assertNull(store.get("", ha)); assertNull(store.get("ha", "")); assertNull(store.getForUrl("ha", "not a url"))
    }

    @Test fun aRecordMovedToAnotherKeyIsRefused() {
        store.put("ha", ha, marker)
        val other = SecretStore.Ref("ha", "https://evil.example:443")
        // 1. The file copied to the other key's path: its own header names the first key.
        File(dir, SecretStore.fileName(SecretStore.Ref("ha", "https://ha.example.com:443"))).copyTo(File(dir, SecretStore.fileName(other)))
        assertNull(store.get("ha", "https://evil.example"))
        // The paths that don't decrypt check the record's own key too: nothing is "there" or "rejected" for the other key.
        store.markRejected("ha", ha)
        assertFalse(store.has("ha", "https://evil.example")); assertFalse(store.isRejected("ha", "https://evil.example"))
        assertFalse(store.markRejected("ha", "https://evil.example"))
        // 2. The header rewritten to the new key as well: the GCM tag still binds the first key, so the cipher refuses it.
        val src = File(dir, SecretStore.fileName(SecretStore.Ref("ha", "https://ha.example.com:443"))).readBytes()
        val needle = "https://ha.example.com:443".toByteArray()
        val at = src.indices.first { i -> needle.indices.all { src[i + it] == needle[it] } }
        val evil = "https://evil.example:443".toByteArray()
        val forged = src.copyOfRange(0, at - 2) + byteArrayOf(0, evil.size.toByte()) + evil + src.copyOfRange(at + needle.size, src.size)
        File(dir, SecretStore.fileName(other)).writeBytes(forged)
        assertNull(store.get("ha", "https://evil.example"))
        assertEquals(marker, store.get("ha", ha)?.reveal())
    }

    @Test fun aDamagedRecordReadsAsMissing() {
        store.put("ha", ha, marker)
        val f = files().single()
        val good = f.readBytes()
        f.writeBytes(good.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() })   // tag
        assertNull(store.get("ha", ha))
        f.writeBytes(good.copyOf(good.size - 5)); assertNull(store.get("ha", ha))
        f.writeBytes(byteArrayOf()); assertNull(store.get("ha", ha))
        f.writeBytes("not a record".toByteArray()); assertNull(store.get("ha", ha))
        f.writeBytes(good); assertEquals(marker, store.get("ha", ha)?.reveal())
        assertFalse(store.has("ha", "https://other.example"))
    }

    @Test fun aLostKeyReadsAsMissingAndNothingIsReturned() {
        store.put("ha", ha, marker)
        val other = SecretStore(dir, TestCipher())   // a different key: the Keystore entry was lost or reset
        assertNull(other.get("ha", ha))
        assertFalse(other.has("ha", ha))             // a record that can't open reads as missing, so the user is asked again
        assertTrue(other.refs().isEmpty())
    }

    // ---- never in the clear -------------------------------------------------------------------------------------

    @Test fun theValueIsNeverOnDiskInTheClear() {
        val values = listOf(marker, "Bearer-token_with+odd/chars=", "é-multibyte-ü")
        values.forEachIndexed { i, v -> assertEquals(SecretStore.PutResult.Saved, store.put("s$i", ha, v)) }
        val on = dir.listFiles().orEmpty().map { it.readBytes() }
        for (v in values) {
            assertTrue(v, on.none { b -> indexOf(b, v.toByteArray()) >= 0 })
            assertTrue(v, on.none { b -> indexOf(b, java.util.Base64.getEncoder().encode(v.toByteArray())) >= 0 })
            assertTrue(v, on.none { b -> indexOf(b, v.reversed().toByteArray()) >= 0 })
        }
        // File names are a hash: neither the secret name nor the host.
        assertTrue(files().none { "s0" in it.name || "example" in it.name || "ha" == it.name.substringBefore('.') })
        assertTrue(dir.walkTopDown().filter { it.isFile }.all { it.name.endsWith(".sec") })
    }

    @Test fun whenTheCipherCantSealNothingIsWrittenAndTheOldValueStays() {
        store.put("ha", ha, marker)
        cipher.failSeal = true
        assertEquals(SecretStore.PutResult.Failed, store.put("ha", ha, "replacement-marker"))
        assertEquals(SecretStore.PutResult.Failed, store.put("wx", ha, "other-marker"))
        cipher.failSeal = false
        assertEquals(marker, store.get("ha", ha)?.reveal())
        assertEquals(1, files().size)                        // no plaintext fallback, no temp left over
        assertNull(store.get("wx", ha))
    }

    @Test fun anUnwritableFolderFailsInsteadOfFallingBack() {
        val blocker = File(tmp.root, "blocked").also { it.writeText("a file where the folder should be") }
        val s = SecretStore(File(blocker, "secrets"), cipher)
        assertEquals(SecretStore.PutResult.Failed, s.put("ha", ha, marker))
        assertNull(s.get("ha", ha))
        assertEquals("a file where the folder should be", blocker.readText())
    }

    @Test fun aValueWithAControlCharacterTheWrongSizeOrNothingIsRefused() {
        for (v in listOf("a\nb", "a\r\nX-Evil: 1", "a\tb", "a\u0000b", "a\u007fb", "a\u001fb"))
            assertEquals(v, SecretStore.PutResult.BadValue, store.put("ha", ha, v))
        assertEquals(SecretStore.PutResult.Empty, store.put("ha", ha, ""))
        assertEquals(SecretStore.PutResult.BadValue, store.put("ha", ha, "a\uD83Db"))                // an unpaired surrogate can't be stored as typed
        assertEquals(SecretStore.PutResult.Empty, store.put("ha", ha, " \n\t "))        // empty after trimming
        assertEquals(SecretStore.PutResult.TooLong, store.put("ha", ha, "a".repeat(SECRET_VALUE_MAX_BYTES + 1) + "\u0001"))   // too long wins over a control character
        assertEquals(SecretStore.PutResult.TooLong, store.put("ha", ha, "a\nb" + "é".repeat(2048)))
        assertEquals(SecretStore.PutResult.BadValue, store.put("ha", ha, "a".repeat(SECRET_VALUE_MAX_BYTES - 1) + "\u0001"))   // exactly 4096 bytes: only the control character
        assertEquals(SecretStore.PutResult.Saved, store.put("hb", ha, "  \n" + "a".repeat(SECRET_VALUE_MAX_BYTES) + " \r\n"))   // the cap is on the trimmed value
        assertEquals("a".repeat(SECRET_VALUE_MAX_BYTES), store.get("hb", ha)?.reveal())                       // and the edges are not stored
        assertEquals(SecretStore.PutResult.Saved, store.put("hb", ha, "  two words\n"))
        assertEquals("two words", store.get("hb", ha)?.reveal())
        assertEquals(SecretStore.PutResult.Saved, store.put("ha", ha, "a".repeat(SECRET_VALUE_MAX_BYTES)))
        assertEquals(SecretStore.PutResult.TooLong, store.put("ha", ha, "a".repeat(SECRET_VALUE_MAX_BYTES + 1)))
        // The cap is UTF-8 bytes, inclusive: 2048 two-byte characters fit, 2049 do not; three- and four-byte too.
        assertEquals(SecretStore.PutResult.Saved, store.put("wx", ha, "é".repeat(2048)))
        assertEquals(SecretStore.PutResult.TooLong, store.put("wx", ha, "é".repeat(2049)))
        assertEquals(SecretStore.PutResult.Saved, store.put("wy", ha, "€".repeat(1365) + "a"))
        assertEquals(SecretStore.PutResult.TooLong, store.put("wy", ha, "€".repeat(1365) + "ab"))
        assertEquals(SecretStore.PutResult.Saved, store.put("wz", ha, "\uD83D\uDE00".repeat(1024)))
        assertEquals(SecretStore.PutResult.TooLong, store.put("wz", ha, "\uD83D\uDE00".repeat(1024) + "a"))
        assertEquals("a".repeat(SECRET_VALUE_MAX_BYTES), store.get("ha", ha)?.reveal())   // the refused ones changed nothing
    }

    // ---- overwrite, rejected, forget, keep ----------------------------------------------------------------------

    @Test fun reEnteringOverwritesInOneRecordAndClearsRejected() {
        store.put("ha", ha, marker)
        assertTrue(store.markRejected("ha", ha))
        assertTrue(store.isRejected("ha", ha))
        assertEquals(marker, store.get("ha", ha)?.reveal())   // the value is kept, only flagged
        assertEquals(SecretStore.PutResult.Saved, store.put("ha", "https://HA.example.com:443/", "second-marker"))
        assertFalse(store.isRejected("ha", ha))
        assertEquals("second-marker", store.get("ha", ha)?.reveal())
        assertEquals(1, files().size)
        assertTrue(files().none { it.name.endsWith(".tmp") })
    }

    @Test fun rejectedSurvivesARestartAndOnlyMarksThatKey() {
        store.put("ha", ha, marker); store.put("wx", ha, "w-marker"); store.put("ha", "https://other.example", "o-marker")
        store.markRejected("ha", ha)
        val again = SecretStore(dir, cipher)
        assertTrue(again.isRejected("ha", ha))
        assertFalse(again.isRejected("wx", ha))
        assertFalse(again.isRejected("ha", "https://other.example"))
        assertFalse(again.markRejected("nope", ha))
        assertFalse(again.isRejected("nope", ha))
        assertEquals(marker, again.get("ha", ha)?.reveal())
    }

    @Test fun forgetDeletesOnlyThatSecret() {
        store.put("ha", ha, marker); store.put("wx", ha, "w-marker"); store.put("ha", "https://other.example", "o-marker")
        assertTrue(store.forget("ha", ha))
        assertNull(store.get("ha", ha)); assertFalse(store.has("ha", ha))
        assertEquals("w-marker", store.get("wx", ha)?.reveal())
        assertEquals("o-marker", store.get("ha", "https://other.example")?.reveal())
        assertFalse(store.forget("ha", ha))                    // already gone
        assertFalse(store.forget("Bad Name", ha))
        assertEquals(2, files().size)
    }

    @Test fun refsListNamesAndOriginsOnlyNeverValues() {
        store.put("wx", "https://api.example.com", "w"); store.put("ha", ha, "zq9-h"); store.put("ha", "http://ha.lan:8123", "l")
        assertEquals(listOf(SecretStore.Ref("ha", "http://ha.lan:8123"), SecretStore.Ref("ha", "https://ha.example.com:443"),
            SecretStore.Ref("wx", "https://api.example.com:443")), store.refs())
        assertFalse(store.refs().toString().contains("zq9"))
    }

    @Test fun aLostKeyMakesHasIsRejectedAndRefsReportNothingButTheFileStaysUntilAReEnter() {
        store.put("ha", ha, marker); store.put("wx", "https://api.example.com", "w"); store.markRejected("ha", ha)
        assertTrue(store.has("ha", ha)); assertTrue(store.isRejected("ha", ha)); assertEquals(2, store.refs().size)
        cipher.failOpen = true                                        // the Keystore key is gone: nothing opens
        assertNull(store.get("ha", ha))
        assertFalse(store.has("ha", ha))                              // reads as missing, so "needs this secret" can show
        assertFalse(store.isRejected("ha", ha))
        assertFalse(store.has("wx", "https://api.example.com"))
        assertEquals(emptyList<SecretStore.Ref>(), store.refs())
        assertEquals(2, files().size)                                  // nothing was deleted: only forget() does that
        cipher.failOpen = false                                        // a key that comes back reads them again
        assertTrue(store.has("ha", ha)); assertEquals(2, store.refs().size)
        cipher.failOpen = true
        assertEquals(SecretStore.PutResult.Saved, store.put("ha", ha, "entered-again"))   // a re-enter replaces the dead record
        cipher.failOpen = false
        assertEquals("entered-again", store.get("ha", ha)?.reveal())
        assertFalse(store.isRejected("ha", ha))
    }

    @Test fun markRejectedOnADeadRecordDoesNothing() {
        store.put("ha", ha, marker)
        val before = files().single().readBytes()
        val v = store.version.value
        cipher.failOpen = true
        assertFalse(store.markRejected("ha", ha))                    // as has() and isRejected(): a record that can't open is missing
        assertFalse(store.markRejected("zz", ha))
        assertArrayEquals(before, files().single().readBytes())      // not rewritten
        assertEquals(v, store.version.value)                          // no change announced
        cipher.failOpen = false
        assertFalse(store.isRejected("ha", ha))                       // the flag was never set
        assertTrue(store.markRejected("ha", ha)); assertTrue(store.isRejected("ha", ha))
    }

    // ---- #397 §6.3: a definitively lost key sweeps what it can't open; any other failure keeps the record ----

    @Test fun whenTheKeyIsDefinitivelyGoneTheRecordsItCantOpenAreDeletedAndReadAsMissing() {
        store.put("ha", ha, marker); store.put("tok", "https://other.example", "t")
        val v = store.version.value
        cipher.keyGone = true
        assertFalse(store.has("ha", ha))                              // reads as missing ...
        assertEquals(0, files().size)                                 // ... and both dead records were deleted
        assertNull(store.get("tok", "https://other.example")); assertTrue(store.refs().isEmpty())
        assertTrue(store.version.value > v)                           // announced, so a card asks again (warn_secret_missing)
        cipher.keyGone = false
        assertEquals(SecretStore.PutResult.Saved, store.put("ha", ha, "again"))   // entering it again works
        assertEquals("again", store.get("ha", ha)?.reveal())
    }

    @Test fun theSweepHappensOnAnyLookupAndOnRefs() {
        for (probe in listOf<() -> Unit>({ store.get("ha", ha) }, { store.getForUrl("ha", "$ha/x") }, { store.isRejected("ha", ha) }, { store.markRejected("ha", ha) }, { store.refs() })) {
            store.put("ha", ha, marker); assertEquals(1, files().size)
            cipher.keyGone = true; probe()
            assertEquals(0, files().size)
            cipher.keyGone = false
        }
    }

    @Test fun aNewKeyMadeOnFirstWriteNeverLeavesTheOldRecordsAsLookalikes() {
        // The alias is gone and the next write would quietly make a new key: the old records are swept first, so nothing stays that the new key can't open.
        store.put("ha", ha, marker); store.put("tok", ha, "t")
        cipher.keyGone = true
        assertEquals(SecretStore.PutResult.Saved, store.put("new", ha, "n"))
        assertEquals(listOf("new"), store.refs().map { it.name })
        assertEquals(1, files().size)
        // And the same through putAll.
        cipher.keyGone = true
        assertEquals(SecretStore.BatchResult.Saved, store.putAll(listOf(SecretStore.Item("a", ha, "x"), SecretStore.Item("b", ha, "y"))))
        assertEquals(listOf("a", "b"), store.refs().map { it.name }); assertEquals(2, files().size)
    }

    @Test fun anyOtherOpenFailureKeepsTheRecordAndIsMissingOnlyForThatAttempt() {
        store.put("ha", ha, marker)
        val before = files().single().readBytes()
        cipher.failOpen = true                                        // a transient or locked Keystore, not a lost key
        assertFalse(store.has("ha", ha)); assertNull(store.get("ha", ha)); assertTrue(store.refs().isEmpty()); assertFalse(store.markRejected("ha", ha))
        assertArrayEquals(before, files().single().readBytes())      // still there, untouched
        cipher.failOpen = false
        assertEquals(marker, store.get("ha", ha)?.reveal())           // the next attempt opens it
    }

    @Test fun aTamperedRecordIsKeptNotSweptBecauseTheKeyIsNotLost() {
        store.put("ha", ha, marker)
        val f = files().single(); val b = f.readBytes(); b[b.size - 1] = (b[b.size - 1].toInt() xor 1).toByte(); f.writeBytes(b)
        assertNull(store.get("ha", ha)); assertFalse(store.has("ha", ha))
        assertEquals(1, files().size)
    }

    @Test fun aKeyThatIsNotGoneNeverSweepsAnything() {
        store.put("ha", ha, marker)
        store.put("tok", ha, "t"); store.get("ha", ha); store.refs(); store.has("tok", ha)
        assertEquals(2, files().size)
    }

    @Test fun aRecordUnderTheWrongKeyIsNotListedEither() {
        store.put("ha", ha, marker)
        val f = files().single()
        val other = File(dir, SecretStore.fileName(SecretStore.Ref("zz", "https://zz.example.com:443")))
        f.copyTo(other)
        assertEquals(listOf(SecretStore.Ref("ha", "https://ha.example.com:443")), store.refs().filter { it.name == "ha" })
        assertFalse(store.has("zz", "https://zz.example.com"))
    }

    @Test fun nothingDeletesASecretButForget() {
        // §6.4: no automatic delete when the last widget leaves the file. The store has no GC or prune entry point.
        val names = SecretStore::class.java.declaredMethods.map { it.name }.filter { !it.contains('$') }
        assertEquals(emptyList<String>(), names.filter { it.startsWith("gc") || it.startsWith("prune") || it.startsWith("clear") || it.startsWith("settle") })
        store.put("ha", ha, marker)
        val again = SecretStore(dir, cipher)   // a restart, a load of a file with no card: nothing here runs
        assertEquals(marker, again.get("ha", ha)?.reveal())
    }

    @Test fun aHalfWrittenTempIsSweptAndNeverRead() {
        dir.mkdirs()
        val half = File(dir, SecretStore.fileName(SecretStore.Ref("ha", "https://ha.example.com:443")) + ".abc123.tmp")
        half.writeBytes("RSEC".toByteArray() + ByteArray(40))
        val s = SecretStore(dir, cipher)
        assertFalse(half.exists())
        assertNull(s.get("ha", ha)); assertEquals(emptyList<SecretStore.Ref>(), s.refs())
    }

    @Test fun versionBumpsOnEveryChangeAndOnlyThen() {
        val v0 = store.version.value
        store.put("ha", ha, marker); val v1 = store.version.value
        store.markRejected("ha", ha); val v2 = store.version.value
        store.get("ha", ha); store.has("ha", ha); store.refs(); val v3 = store.version.value
        store.put("Bad", ha, marker); store.forget("nope", ha); val v4 = store.version.value
        store.forget("ha", ha); val v5 = store.version.value
        assertTrue(v0 < v1 && v1 < v2 && v2 == v3 && v3 == v4 && v4 < v5)
    }

    // ---- the value object never prints --------------------------------------------------------------------------

    @Test fun aSecretValueNeverPrints() {
        store.put("ha", ha, marker)
        val v = store.get("ha", ha)!!
        assertEquals("[secret]", v.toString())
        assertFalse("template: $v ${listOf(v)} ${mapOf("k" to v)}".contains("zq9"))
        assertFalse(String.format("%s", v).contains("zq9"))
        assertEquals(marker.length, v.length)
        assertNotEquals(v, store.get("ha", ha))          // identity, never by content
        v.wipe()
        assertFalse(v.reveal().contains("zq9"))
        assertEquals("[secret]", SecretValue.MASK)
    }

    @Test fun exceptionsAndResultsCarryNoValueNameOrOrigin() {
        cipher.failSeal = true
        val r = store.put("ha", ha, marker)
        assertEquals("Failed", r.toString())
        assertFalse(SecretStoreException("the Keystore couldn't seal the value (X)").message!!.contains("ha"))
        // The real cipher's failure message names the exception class only (checked with Robolectric's missing Keystore in SecretStoreWiringTest).
    }

    private fun indexOf(hay: ByteArray, needle: ByteArray): Int {
        if (needle.isEmpty() || needle.size > hay.size) return -1
        outer@ for (i in 0..hay.size - needle.size) { for (j in needle.indices) if (hay[i + j] != needle[j]) continue@outer; return i }
        return -1
    }
}
