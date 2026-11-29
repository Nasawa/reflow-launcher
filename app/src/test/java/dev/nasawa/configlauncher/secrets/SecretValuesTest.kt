package dev.nasawa.configlauncher.secrets

import org.junit.Assert.*
import org.junit.Test

/** #366 RW-7, Archimedes' rulings: one normalizer and one inclusive UTF-8 byte cap, shared by entry and RW-7b import. */
class SecretValuesTest {
    private fun status(s: String) = SecretValues.normalize(s).status

    @Test fun theCapIs4096BytesAndIsANamedConstant() = assertEquals(4096, SECRET_VALUE_MAX_BYTES)

    @Test fun theCapIsInclusiveAndCountsUtf8BytesNotCharacters() {
        // One byte, two bytes ("é"), three bytes ("€") and four bytes (an emoji, a surrogate pair): 4096 fits, 4097 doesn't.
        val at = listOf("a".repeat(4096), "é".repeat(2048), "€".repeat(1365) + "a", "\uD83D\uDE00".repeat(1024), "é".repeat(2047) + "ab")
        val over = listOf("a".repeat(4097), "é".repeat(2048) + "a", "€".repeat(1365) + "ab", "\uD83D\uDE00".repeat(1024) + "a", "é".repeat(2047) + "abc")
        for (v in at) { assertEquals(4096, v.toByteArray(Charsets.UTF_8).size); assertEquals(SecretValues.Status.Ok, status(v)); assertTrue(SecretValues.fits(v)) }
        for (v in over) { assertEquals(4097, v.toByteArray(Charsets.UTF_8).size); assertEquals(SecretValues.Status.TooLong, status(v)); assertFalse(SecretValues.fits(v)) }
        // 2048 characters of 4 bytes would pass a character count and not a byte count.
        assertEquals(SecretValues.Status.TooLong, status("\uD83D\uDE00".repeat(2048)))
    }

    @Test fun surroundingWhitespaceIsTrimmedAndInnerSpacesStay() {
        val n = SecretValues.normalize("  \t abc def  ghi \r\n")
        assertEquals(SecretValues.Status.Ok, n.status)
        assertEquals("abc def  ghi", n.value)
        assertEquals("a b", SecretValues.normalize(" a b ").value)
    }

    @Test fun theCapAppliesAfterTrimming() {
        assertEquals(SecretValues.Status.Ok, status("  " + "a".repeat(4096) + "\n"))
        assertEquals(SecretValues.Status.TooLong, status("  " + "a".repeat(4097) + "\n"))
    }

    @Test fun emptyAfterTrimmingIsRefused() {
        for (v in listOf("", " ", "   ", "\n", "\r\n", "\t \n")) {
            val n = SecretValues.normalize(v)
            assertEquals(v, SecretValues.Status.Empty, n.status)
            assertNull(n.value)
        }
    }

    @Test fun aControlCharacterInsideIsRefused() {
        for (v in listOf("a\nb", "a\r\nX-Evil: 1", "a\tb", "a\u0000b", "a\u001fb", "a\u007fb", "\u0000a", "a\u0000"))
            assertEquals(v.replace("\u0000", "<NUL>"), SecretValues.Status.ControlCharacter, status(v))
        assertFalse(SecretValues.hasControl("a b é €"))
        assertTrue(SecretValues.hasControl("\u007f"))
    }

    @Test fun tooLongBeatsAControlCharacterAndEmptyBeatsBoth() {
        assertEquals(SecretValues.Status.TooLong, status("a".repeat(4096) + "\u0001"))
        assertEquals(SecretValues.Status.TooLong, status("\u0000" + "a".repeat(4096)))
        assertEquals(SecretValues.Status.TooLong, status("a\nb" + "é".repeat(2048)))
        assertEquals(SecretValues.Status.ControlCharacter, status("a".repeat(4095) + "\u0001"))   // 4096 bytes passes the cap
        assertEquals(SecretValues.Status.Empty, status(" \n"))
        // The cap is measured on the trimmed value: a trailing line break does not tip it over, and does not count as the control character.
        assertEquals(SecretValues.Status.Ok, status("a".repeat(4096) + "\n"))
    }

    @Test fun anUnpairedSurrogateIsRefusedAsAControlCharacter() {
        // It can't be written as UTF-8 (it would be stored as "?"), so it is refused, not counted as 3 bytes and kept.
        for (v in listOf("a\uD83Db", "\uD83D", "a\uDE00", "\uDE00\uD83D\uDE00", "x\uD83D\uD83D\uDE00", "\uD83D\uDE00\uD83D"))
            assertEquals(v.map { it.code.toString(16) }.toString(), SecretValues.Status.ControlCharacter, status(v))
        assertEquals(SecretValues.Status.Ok, status("ok \uD83D\uDE00 ok"))           // a proper pair is fine
        assertEquals(SecretValues.Status.TooLong, status("a".repeat(4096) + "\uD83D"))  // order: too long first
        assertTrue(SecretValues.hasControl("\uD83D"))
        assertFalse(SecretValues.hasControl("\uD83D\uDE00"))
    }

    @Test fun aNormalizedValueNeverPrintsItsText() {
        val n = SecretValues.normalize("zq9-marker-value")
        assertFalse(n.toString().contains("zq9"))
        assertEquals("zq9-marker-value", n.value)
    }
}
