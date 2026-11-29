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

    @Test fun peekListsNewReplaceAndRebindRowsInFileOrder() {
        store.put("ha", ha, "old-marker")
        store.put("tok", "https://old.example:443", "old-marker")
        val r = rows(file(entry("ha", "https://HA.example.com", "x1"), entry("tok", "https://new.example", "x2"), entry("fresh", "http://lan.local:8080", "x3")))
        assertEquals(listOf(
            SecretImport.Row("ha", ha, SecretImport.Kind.Replace),
            SecretImport.Row("tok", "https://new.example:443", SecretImport.Kind.Rebind, "https://old.example:443"),
            SecretImport.Row("fresh", "http://lan.local:8080", SecretImport.Kind.New)), r)
    }

    @Test fun aRecordThatDoesNotOpenIsNotReplaceOrRebind() {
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
        assertEquals(2, r.imported); assertEquals(0, r.skipped); assertEquals(0, r.failed)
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
        assertEquals(2, atCap.imported); assertEquals(0, atCap.skipped)
        assertEquals(SECRET_VALUE_MAX_BYTES, store.get("ha", ha)!!.reveal().toByteArray().size)
        val over = run("a".repeat(SECRET_VALUE_MAX_BYTES + 1))
        assertEquals(1, over.imported); assertEquals(1, over.skipped)       // the long one skipped, the other still imported
        assertEquals(SECRET_VALUE_MAX_BYTES, store.get("ha", ha)!!.reveal().toByteArray().size)   // and the old value was not touched
        // Bytes, not characters: 1365 three-byte characters is 4095 bytes, 1366 is 4098.
        assertEquals(2, run("€".repeat(1365)).imported)
        assertEquals(1, run("€".repeat(1366)).skipped)
        // The same files are unreadable at the real 4 KiB cap.
        assertTrue(SecretImport.import(file(entry("ha", ha, "a".repeat(4100))), store).unreadable)
    }

    @Test fun anEntryThatFailsNormalizationIsSkippedAndTheOthersStillImport() {
        val r = SecretImport.import(file(
            entry("empty", ha, "   "), entry("tab", ha, "a\\tb"), entry("nul", ha, "a\\u0000b"), entry("lone", ha, "a\\ud800b"),
            entry("lonelow", ha, "a\\udc00b"), entry("esc", ha, "line\\nbreak"), entry("good", ha, "g-marker")), store)
        assertEquals(1, r.imported); assertEquals(6, r.skipped); assertEquals(0, r.failed)
        assertEquals(listOf("good"), store.refs().map { it.name })
    }

    @Test fun aValueThatIsNotAStringOrNotValidUtf8IsSkipped() {
        val badUtf8 = b("""{"secrets":[{"name":"a","origin":"$ha","value":"x""") + byteArrayOf(0xC3.toByte()) + b("""y"},{"name":"b","origin":"$ha","value":123},{"name":"c","origin":"$ha"},{"name":"d","origin":"$ha","value":"ok"}]}""")
        val r = SecretImport.import(badUtf8, store)
        assertEquals(1, r.imported); assertEquals(3, r.skipped)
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
        assertEquals(1, r.imported); assertEquals(2, r.skipped)
    }

    @Test fun aStoreFailureIsCountedFailedAndTheRestStillTried() {
        cipher.failSeal = true
        val r = SecretImport.import(file(entry("a", ha, "x"), entry("b", ha, "y")), store)
        assertEquals(0, r.imported); assertEquals(2, r.failed)
        assertTrue(store.refs().isEmpty())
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
