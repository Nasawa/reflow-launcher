package dev.nasawa.configlauncher.secrets

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** #367 RW-7b: the import file's rules on the JVM. Values are made-up markers. No clock, no Android. */
class SecretImportTest {
    @get:Rule val tmp = TemporaryFolder()
    private val cipher = TestCipher()
    private val store by lazy { SecretStore(File(tmp.root, "secrets"), cipher) }
    private val ha = "https://ha.example.com:443"

    private fun b(s: String) = s.toByteArray(Charsets.UTF_8)
    private fun entry(name: String, origin: String, value: String) = """{"name":"$name","origin":"$origin","value":"$value"}"""
    private fun file(vararg e: String) = b("""{"secrets":[${e.joinToString(",")}]}""")
    private fun rows(bytes: ByteArray) = (SecretImport.peek(bytes, store) as SecretImport.Peek.Rows).rows

    // ---- peek: the rows ------------------------------------------------------------------------------------------

    @Test fun peekListsNewReplaceAndOtherOriginRowsInFileOrder() {
        store.put("ha", ha, "old-marker")
        store.put("tok", "https://old.example:443", "old-marker")
        val r = rows(file(entry("ha", "https://HA.example.com", "x1"), entry("tok", "https://new.example", "x2"), entry("fresh", "http://lan.local:8080", "x3")))
        assertEquals(listOf(
            SecretImport.Row("ha", ha, SecretImport.Kind.Replace),
            SecretImport.Row("tok", "https://new.example:443", SecretImport.Kind.OtherOrigin, "https://old.example:443"),
            SecretImport.Row("fresh", "http://lan.local:8080", SecretImport.Kind.New)), r)
    }

    @Test fun aRecordThatDoesNotOpenIsNotReplaceOrOtherOrigin() {
        store.put("ha", ha, "old-marker")
        cipher.failOpen = true
        assertEquals(SecretImport.Kind.New, rows(file(entry("ha", ha, "x")))[0].kind)
    }

    @Test fun peekSkipsAnEntryWithABadNameOrOriginAndDoesNotListIt() {
        val r = rows(file(entry("Bad Name", ha, "x"), entry("ok", "ftp://x.example", "x"), entry("ok", "not a url", "x"), entry("good", ha, "x")))
        assertEquals(listOf("good"), r.map { it.name })
        assertTrue(SecretImport.peek(file(entry("Bad Name", ha, "x")), store) is SecretImport.Peek.Unreadable)   // nothing valid
    }

    @Test fun aRepeatedNameAndOriginIsOneRow() {
        val r = rows(file(entry("ha", ha, "a"), entry("other", ha, "b"), entry("ha", "https://ha.example.com", "c")))
        assertEquals(listOf("ha", "other"), r.map { it.name })
    }

    @Test fun peekNeverReadsAValue() {
        // A value that is not valid UTF-8 or holds a lone surrogate escape still lets peek list the row: it isn't decoded.
        val bad = b("""{"secrets":[{"name":"ha","origin":"$ha","value":"a""").plus(byteArrayOf(0xC3.toByte())).plus(b("""\ud800"}]}"""))
        assertEquals(1, rows(bad).size)
        assertEquals(1, rows(b("""{"secrets":[{"name":"ha","origin":"$ha","value":12.5e3}]}""")).size)
        assertEquals(1, rows(b("""{"secrets":[{"name":"ha","origin":"$ha","value":null}]}""")).size)
    }

    // ---- peek: an unreadable file --------------------------------------------------------------------------------

    @Test fun aFileThatIsNotThisShapeIsUnreadable() {
        val v = entry("ha", ha, "x")
        for (s in listOf(
            "", "not json", "[]", "{}", """{"secrets":[]}""", """{"secrets":{}}""", """{"secrets":[$v]""", """{"secrets":[$v]} x""",
            """{"secrets":[$v],"extra":1}""", """{"other":[$v]}""", """{"secrets":[$v,]}""", """{"secrets":[{"name":"ha","origin":"$ha","value":"x","note":"y"}]}""",
            """{"secrets":[{"name":"ha","name":"ha","origin":"$ha","value":"x"}]}""",
            """{"secrets":[{"name":"ha","origin":"$ha","value":{"a":1}}]}""", """{"secrets":[{"name":"ha","origin":"$ha","value":["x"]}]}""",
            """{"secrets":[[]]}""", """{"secrets":["x"]}""", "{\"secrets\":[{\"name\":\"ha\",\"origin\":\"$ha\",\"value\":\"a\nb\"}]}",
            """{"secrets":[{"name":"ha","origin":"$ha","value":"\q"}]}""", """{"secrets":[{"name":"ha","origin":"$ha","value":"\u12"}]}""",
        )) assertTrue(s, SecretImport.peek(b(s), store) is SecretImport.Peek.Unreadable)
    }

    @Test fun theFileCapsAre4KiBAnd16Entries() {
        val e = (1..16).map { entry("n$it", ha, "x") }
        assertEquals(16, rows(file(*e.toTypedArray())).size)
        assertTrue(SecretImport.peek(file(*(e + entry("n17", ha, "x")).toTypedArray()), store) is SecretImport.Peek.Unreadable)
        val pad = " ".repeat(SecretImport.MAX_FILE_BYTES - file(entry("ha", ha, "x")).size)
        val atCap = b(String(file(entry("ha", ha, "x")), Charsets.UTF_8) + pad)
        assertEquals(SecretImport.MAX_FILE_BYTES, atCap.size)
        assertEquals(1, rows(atCap).size)
        assertTrue(SecretImport.peek(atCap + b(" "), store) is SecretImport.Peek.Unreadable)
    }

    @Test fun aLeadingByteOrderMarkAndOddWhitespaceAreFine() {
        assertEquals(1, rows(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + b(" \r\n\t{ \"secrets\" : [ { \"value\" : \"x\" , \"origin\":\"$ha\", \"name\":\"ha\" } ] }\n")).size)
    }

    // ---- import --------------------------------------------------------------------------------------------------

    @Test fun importWritesEachGoodEntryAsAnOverwrite() {
        store.put("ha", ha, "old-marker")
        val r = SecretImport.import(file(entry("ha", "https://ha.example.com", "  new-marker  "), entry("tok", "http://lan.local:8080", "t-marker")), store)
        assertEquals(2, r.imported); assertEquals(0, r.skipped.size); assertEquals(0, r.failed)
        assertEquals("new-marker", store.get("ha", ha)?.reveal())
        assertEquals("t-marker", store.get("tok", "http://lan.local:8080")?.reveal())
    }

    @Test fun importClearsARejectedFlagLikeAnyEntry() {
        store.put("ha", ha, "old-marker"); store.markRejected("ha", ha)
        SecretImport.import(file(entry("ha", ha, "new-marker")), store)
        assertFalse(store.isRejected("ha", ha))
    }

    @Test fun anEntryOverTheValueCapIsSkippedAndTheCapItselfPasses() {
        // A 4 KiB file can't hold a value that long, so these use the test-only bigger file cap; the value rule is SecretValues.normalize's.
        val big = 100_000
        fun run(value: String) = SecretImport.import(file(entry("ha", ha, value), entry("ok", ha, "fine")), store, big)
        val atCap = run("a".repeat(SECRET_VALUE_MAX_BYTES))
        assertEquals(2, atCap.imported); assertEquals(0, atCap.skipped.size)
        assertEquals(SECRET_VALUE_MAX_BYTES, store.get("ha", ha)!!.reveal().toByteArray().size)
        val over = run("a".repeat(SECRET_VALUE_MAX_BYTES + 1))
        assertEquals(1, over.imported); assertEquals(1, over.skipped.size)       // the long one skipped, the other still imported
        assertEquals(SECRET_VALUE_MAX_BYTES, store.get("ha", ha)!!.reveal().toByteArray().size)   // and the old value was not touched
        // Bytes, not characters: 1365 three-byte characters is 4095 bytes, 1366 is 4098.
        assertEquals(2, run("€".repeat(1365)).imported)
        assertEquals(1, run("€".repeat(1366)).skipped.size)
        // The same files are unreadable at the real 4 KiB cap.
        assertTrue(SecretImport.import(file(entry("ha", ha, "a".repeat(4100))), store).unreadable)
    }

    @Test fun anEntryThatFailsNormalizationIsSkippedAndTheOthersStillImport() {
        val r = SecretImport.import(file(
            entry("empty", ha, "   "), entry("tab", ha, "a\\tb"), entry("nul", ha, "a\\u0000b"), entry("lone", ha, "a\\ud800b"),
            entry("lonelow", ha, "a\\udc00b"), entry("esc", ha, "line\\nbreak"), entry("good", ha, "g-marker")), store)
        assertEquals(1, r.imported); assertEquals(6, r.skipped.size); assertEquals(0, r.failed)
        assertEquals(listOf("good"), store.refs().map { it.name })
    }

    @Test fun aValueThatIsNotAStringOrNotValidUtf8IsSkipped() {
        val badUtf8 = b("""{"secrets":[{"name":"a","origin":"$ha","value":"x""") + byteArrayOf(0xC3.toByte()) + b("""y"},{"name":"b","origin":"$ha","value":123},{"name":"c","origin":"$ha"},{"name":"d","origin":"$ha","value":"ok"}]}""")
        val r = SecretImport.import(badUtf8, store)
        assertEquals(1, r.imported); assertEquals(3, r.skipped.size)
        assertEquals(listOf("d"), store.refs().map { it.name })
    }

    @Test fun aPairEscapeAndRawUtf8DecodeToTheSameValue() {
        SecretImport.import(file(entry("a", ha, "p\\ud83d\\ude00q"), entry("b", ha, "p😀q"), entry("c", ha, "caf\\u00e9"), entry("d", ha, "café")), store)
        assertEquals("p😀q", store.get("a", ha)?.reveal()); assertEquals("p😀q", store.get("b", ha)?.reveal())
        assertEquals("café", store.get("c", ha)?.reveal()); assertEquals("café", store.get("d", ha)?.reveal())
    }

    @Test fun aRepeatedNameAndOriginImportsOnceTheLastOneWinning() {
        val r = SecretImport.import(file(entry("ha", ha, "first"), entry("ha", "https://ha.example.com", "second")), store)
        assertEquals(1, r.imported)
        assertEquals("second", store.get("ha", ha)?.reveal())
    }

    @Test fun anEntryWithABadNameOrOriginIsSkipped() {
        val r = SecretImport.import(file(entry("Bad Name", ha, "x"), entry("ok", "ftp://x", "x"), entry("good", ha, "x")), store)
        assertEquals(1, r.imported); assertEquals(2, r.skipped.size)
    }

    @Test fun anEncryptionFailureOnTheFirstValueImportsNothing() {
        cipher.failSeal = true
        val r = SecretImport.import(file(entry("a", ha, "x"), entry("b", ha, "y")), store)
        assertEquals(0, r.imported); assertEquals(2, r.failed); assertFalse(r.partial)
        assertTrue(store.refs().isEmpty())
    }

    private fun snapshotOfFolder() = File(tmp.root, "secrets").listFiles().orEmpty().associate { it.name to it.readBytes().toList() }

    @Test fun anEncryptionFailureOnEntryNWritesNothingAtAll() {
        // "keep" and "rej" already hold old values. The Keystore gives out on the 4th seal: not even the first three are written.
        store.put("keep", ha, "old-keep"); store.put("rej", ha, "old-rej"); store.markRejected("rej", ha)
        val before = snapshotOfFolder()
        val v = store.version.value
        cipher.failSealAfter = 3
        val r = SecretImport.import(file(entry("keep", ha, "new-keep"), entry("rej", ha, "new-rej"), entry("fresh", ha, "new-fresh"), entry("last", ha, "new-last")), store)
        cipher.failSealAfter = -1
        assertEquals(0, r.imported); assertEquals(4, r.failed); assertEquals(0, r.skipped.size); assertFalse(r.partial)
        assertEquals(before, snapshotOfFolder())                      // byte for byte: nothing written, nothing rolled back
        assertEquals(v, store.version.value)
        assertEquals("old-keep", store.get("keep", ha)?.reveal()); assertTrue(store.isRejected("rej", ha))
    }

    @Test fun aFileSystemFailureInTheCommitKeepsWhatWasWrittenAndSaysSo() {
        // The third target can't be written (a non-empty folder sits where its record file goes). Earlier writes stay: re-importing is idempotent.
        val dir = File(tmp.root, "secrets").also { it.mkdirs() }
        val blocked = File(dir, SecretStore.fileName(SecretStore.Ref("c", ha)))
        blocked.mkdirs(); File(blocked, "x").writeText("x")
        val r = SecretImport.import(file(entry("a", ha, "x"), entry("b", ha, "y"), entry("c", ha, "z"), entry("d", ha, "w")), store)
        assertEquals(0, r.imported); assertEquals(4, r.failed); assertTrue(r.partial)
        assertEquals("x", store.get("a", ha)?.reveal()); assertEquals("y", store.get("b", ha)?.reveal()); assertNull(store.get("d", ha))
        blocked.deleteRecursively()
        val again = SecretImport.import(file(entry("a", ha, "x"), entry("b", ha, "y"), entry("c", ha, "z"), entry("d", ha, "w")), store)
        assertEquals(4, again.imported); assertEquals("z", store.get("c", ha)?.reveal())   // the retry is safe and finishes the job
    }

    @Test fun anEncryptionFailureCanBeRetriedAndThenSucceeds() {
        cipher.failSealAfter = 1
        assertEquals(2, SecretImport.import(file(entry("a", ha, "x"), entry("b", ha, "y")), store).failed)
        assertTrue(store.refs().isEmpty())
        cipher.failSealAfter = -1
        val r = SecretImport.import(file(entry("a", ha, "x"), entry("b", ha, "y")), store)
        assertEquals(2, r.imported); assertEquals(0, r.failed)
    }

    @Test fun skippedEntriesDoNotBlockAndAreNotCountedAsFailures() {
        cipher.failSealAfter = 1
        val r = SecretImport.import(file(entry("a", ha, "x"), entry("empty", ha, "  "), entry("b", ha, "y")), store)
        assertEquals(0, r.imported); assertEquals(1, r.skipped.size); assertEquals(2, r.failed)
        assertTrue(store.refs().isEmpty())
    }

    // ---- value rules at import time, and zero valid rows (reflow-widgets.md §6.6) ----

    @Test fun aFileWhoseValuesAreAllInvalidIsUnreadableAndWritesNothing() {
        store.put("keep", ha, "old")
        val before = snapshotOfFolder()
        for (bad in listOf("\\u0000", "   ", "a\\u2028b", "a\\u0085b", "\\ud800")) {
            val r = SecretImport.import(file(entry("a", ha, bad), entry("b", ha, bad)), store)
            assertTrue(bad, r.unreadable); assertEquals(0, r.imported); assertEquals(0, r.failed); assertEquals(2, r.skipped.size)
        }
        assertEquals(before, snapshotOfFolder())
        // One entry whose value is a lone NUL escape (the file otherwise valid) is unreadable, nothing written.
        val one = SecretImport.import(b("""{"secrets":[{"name":"a","origin":"$ha","value":"\u0000"}]}"""), store)
        assertTrue(one.unreadable); assertEquals(1, one.skipped.size)
        assertEquals(before, snapshotOfFolder())
    }

    @Test fun aMixOfValidAndInvalidValuesImportsOnlyTheValidOnes() {
        val r = SecretImport.import(file(entry("a", ha, "good-a"), entry("b", ha, "\\u0000"), entry("c", ha, "good-c"), entry("d", ha, "x\\u2029y")), store)
        assertFalse(r.unreadable); assertEquals(2, r.imported); assertEquals(2, r.skipped.size); assertEquals(0, r.failed)
        assertEquals(listOf("a", "c"), store.refs().map { it.name })
        assertEquals(listOf(1, 3), r.skipped.map { it.index })
    }

    @Test fun aNameThatAppearsTwiceIsOnlySkippedWhenItsLastValueIsBad() {
        val ok = SecretImport.import(file(entry("a", ha, "\\u0000"), entry("a", ha, "fine")), store)
        assertEquals(1, ok.imported); assertEquals(0, ok.skipped.size)
        val bad = SecretImport.import(file(entry("b", ha, "fine"), entry("b", ha, "\\u0000"), entry("c", ha, "ok")), store)
        assertEquals(1, bad.imported); assertEquals(listOf(1), bad.skipped.map { it.index })
        assertNull(store.get("b", ha))
    }

    // ---- warn_secret_import_skipped: one line per entry, names and origins only ----

    private val tail = "has a name, origin or value that can't be used, so it was skipped. Fix that entry and add it in a new import file."

    @Test fun aSkippedEntryWithAGoodNameAndOriginIsQuotedWithItsOrigin() {
        val r = SecretImport.import(b("""{"secrets":[{"name":"api-token","origin":"https://metrics.example.com:443","value":"x\u0000y"},{"name":"ok","origin":"$ha","value":"fine"}]}"""), store)
        assertEquals(listOf("secrets.import.json: \"api-token\" for https://metrics.example.com $tail"), r.skipped.map { it.line() })
    }

    @Test fun aBadNameIsNeverEchoedAndUsesTheEntryPosition() {
        val secretLooking = "Zq9-Marker_Name"                                   // fails the name rule (capitals, underscore)
        val r = SecretImport.import(file(entry("ok", ha, "fine"), entry(secretLooking, ha, "x"), entry("", "https://metrics.example.com", "x")), store)
        assertEquals(listOf(
            "secrets.import.json: entries[1] for https://ha.example.com $tail",
            "secrets.import.json: entries[2] for https://metrics.example.com $tail"), r.skipped.map { it.line() })
        assertTrue(r.skipped.none { secretLooking in it.line() })
    }

    @Test fun anOriginThatFailsCanonicalizationIsDroppedAndNotEchoed() {
        val r = SecretImport.import(file(entry("ok", ha, "fine"), entry("tok", "ftp://Zq9-Marker.example", "x"), entry("Bad", "ftp://Zq9-Marker.example", "x")), store)
        assertEquals(listOf("secrets.import.json: \"tok\" $tail", "secrets.import.json: entries[2] $tail"), r.skipped.map { it.line() })
        assertTrue(r.skipped.none { "Zq9" in it.line() })
    }

    @Test fun anEntryWithANonStringNameOrNoValueUsesThePositionOrIsQuoted() {
        val r = SecretImport.import(b("""{"secrets":[{"name":5,"origin":"$ha","value":"x"},{"name":"a","origin":"$ha"},{"name":"b","origin":"$ha","value":"fine"}]}"""), store)
        assertEquals(listOf("secrets.import.json: entries[0] for https://ha.example.com $tail", "secrets.import.json: \"a\" for https://ha.example.com $tail"), r.skipped.map { it.line() })
    }

    @Test fun peekReportsNameAndOriginSkipsInFileOrderButNotValueSkips() {
        val p = SecretImport.peek(file(entry("Bad", ha, "x"), entry("ok", ha, "\\u0000"), entry("ok2", "ftp://x", "y")), store) as SecretImport.Peek.Rows
        assertEquals(listOf("ok"), p.rows.map { it.name })               // the value isn't looked at yet
        assertEquals(listOf(0, 2), p.skipped.map { it.index })
    }

    @Test fun noSkippedLineHoldsAValue() {
        val marker = "zq9-marker-value-48151623"
        val r = SecretImport.import(file(entry("ok", ha, "fine"), entry("tok", ha, marker + "\\u0000"), entry("Bad Name", ha, marker)), store)
        assertTrue(r.skipped.none { marker in it.line() })
        assertFalse(marker in r.toString())
    }

    @Test fun aFileThatChangedShapeAfterPeekIsUnreadableAtImport() {
        val r = SecretImport.import(b("not json"), store)
        assertTrue(r.unreadable); assertEquals(0, r.imported)
    }

    // ---- no value anywhere it could leak -------------------------------------------------------------------------

    @Test fun noToStringHoldsAValueAndTheRowsHoldNoValue() {
        val marker = "zq9-marker-value-48151623"
        val bytes = file(entry("ha", ha, marker))
        val p = SecretImport.peek(bytes, store)
        val r = SecretImport.import(bytes, store)
        val seen = listOf(p.toString(), (p as SecretImport.Peek.Rows).rows.toString(), r.toString())
        for (s in seen) assertFalse(s, marker in s)
        // And a Row has no field that could carry one.
        assertEquals(setOf("name", "origin", "kind", "oldOrigin"), SecretImport.Row::class.java.declaredFields.map { it.name }.filter { !it.startsWith("\$") }.toSet())
    }
}
