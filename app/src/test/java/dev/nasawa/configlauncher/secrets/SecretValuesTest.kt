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

    // ---- #397: the explicit trim set and the control set ----

    private val trimmed = listOf(
        0x09, 0x0A, 0x0B, 0x0C, 0x0D, 0x20, 0x85, 0xA0, 0x1680, 0x2000, 0x2001, 0x2002, 0x2003, 0x2004, 0x2005, 0x2006,
        0x2007, 0x2008, 0x2009, 0x200A, 0x2028, 0x2029, 0x202F, 0x205F, 0x3000, 0x200B, 0xFEFF)

    @Test fun theTrimSetIsExactlyTheNamedOne() {
        assertEquals(trimmed, SecretValues.TRIM_SET.map { it.code })
    }

    @Test fun everyCharacterOfTheTrimSetIsTrimmedAtBothEnds() {
        for (c in trimmed) {
            val ch = c.toChar()
            val n = SecretValues.normalize("$ch$ch" + "v" + "$ch")
            assertEquals("U+%04X".format(c), SecretValues.Status.Ok, n.status)
            assertEquals("U+%04X".format(c), "v", n.value)
            assertEquals("U+%04X".format(c), SecretValues.Status.Empty, status("$ch$ch"))     // and alone it is empty
        }
    }

    @Test fun theSpecificTrimVectors() {
        assertEquals("v", SecretValues.normalize("\u0085v\u0085").value)
        assertEquals("v", SecretValues.normalize("\u200Bv\u200B").value)
        assertEquals("v", SecretValues.normalize("\uFEFFv").value)
        assertEquals("v", SecretValues.normalize("\u00A0\u3000v\u2028\u2029").value)
    }

    @Test fun u001CToU001FAreNotTrimmedTheyAreRefused() {
        for (c in 0x1C..0x1F) {
            val ch = c.toChar()
            assertEquals(SecretValues.Status.ControlCharacter, status("${ch}v${ch}"))
            assertEquals(SecretValues.Status.ControlCharacter, status("${ch}v"))
            assertEquals(SecretValues.Status.ControlCharacter, status("v${ch}"))
            assertEquals(SecretValues.Status.ControlCharacter, status("${ch}"))              // not empty: it isn't trimmed
        }
    }

    @Test fun u180eAndOtherNonMembersAreNotTrimmed() {
        // U+180E (Mongolian vowel separator) and U+2060 (word joiner) are not in the set: kept at the ends.
        assertEquals("\u180Ev", SecretValues.normalize("\u180Ev").value)
        assertEquals("v\u2060", SecretValues.normalize("v\u2060").value)
    }

    @Test fun everyClassOfControlCharacterInsideIsRefused() {
        val inside = listOf(0x00, 0x01, 0x09, 0x0A, 0x0D, 0x1B, 0x1C, 0x1F, 0x7F, 0x80, 0x85, 0x8D, 0x9F, 0x2028, 0x2029)
        for (c in inside) assertEquals("U+%04X".format(c), SecretValues.Status.ControlCharacter, status("a${c.toChar()}b"))
        // Trimmed at the ends, refused inside, for the three that are in both sets.
        for (c in listOf(0x85, 0x2028, 0x2029)) {
            assertEquals(SecretValues.Status.Ok, status("${c.toChar()}ab${c.toChar()}"))
            assertEquals(SecretValues.Status.ControlCharacter, status("a${c.toChar()}b"))
        }
        // The neighbours that are not controls stay fine: U+00A0 inside (a space), U+00A1, U+2027, U+202A.
        for (c in listOf(0xA0, 0xA1, 0x2027, 0x202A, 0x200B, 0xFEFF, 0x180E)) assertEquals("U+%04X".format(c), SecretValues.Status.Ok, status("a${c.toChar()}b"))
    }

    @Test fun theOrderIsTrimEmptyTooLongThenControl() {
        assertEquals(SecretValues.Status.Empty, status("\u0085\u200B\uFEFF"))
        assertEquals(SecretValues.Status.TooLong, status("\u0085" + "a".repeat(4097) + "\uFEFF"))
        assertEquals(SecretValues.Status.TooLong, status("a".repeat(4096) + "\u0085b"))   // too long beats the control
        assertEquals(SecretValues.Status.Ok, status("\u0085" + "a".repeat(4096) + "\u200B"))
    }

    @Test fun aLoneSurrogateCountsAsThreeBytesTowardTheCapAndIsThenRefusedAsAControlCharacter() {
        assertEquals(SecretValues.Status.ControlCharacter, status("a".repeat(4093) + "\uD83D"))   // 4093 + 3 = 4096: within the cap, then refused
        assertEquals(SecretValues.Status.ControlCharacter, status("\uDE00" + "a".repeat(4093)))
        assertEquals(SecretValues.Status.TooLong, status("a".repeat(4094) + "\uD83D"))            // 4094 + 3 = 4097: too long wins
        assertEquals(SecretValues.Status.TooLong, status("\uD83D".repeat(1366)))                  // 1366 * 3 = 4098
        assertEquals(SecretValues.Status.ControlCharacter, status("\uD83D".repeat(1365)))         // 4095
    }
}
