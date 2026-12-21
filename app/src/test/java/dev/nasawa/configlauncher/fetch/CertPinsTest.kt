package dev.nasawa.configlauncher.fetch

import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Base64

/** #371 TOFU M1 (docs/design/tofu-https.md §4, §7 M1, §8.6): the device-local pin store and the whole-leaf SHA-256 fingerprint. */
class CertPinsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dir get() = File(tmp.root, "consent")
    private val file get() = File(dir, CertPins.FILE)
    private var now = 1_797_000_000_000L
    private fun store() = CertPins(dir) { now }

    private val a = "https://ha.example.com:8123"
    private val b = "https://192.0.2.10:443"
    private val fa = "7E6E2B659A5C8C4519B7FB40F9FF8132A7B52884741B48D26164AFB76E2DC2C1"
    private val fb = "BA7816BF8F01CFEA414140DE5DAE2223B00361A396177A9CB410FF61F20015AD"
    private val fc = "E3B0C44298FC1C149AFBF4C8996FB92427AE41E4649B934CA495991B7852B855"

    private fun write(text: String) { dir.mkdirs(); file.writeText(text) }
    private fun entry(origin: String, sha: String, at: String = "1797000000000") =
        """{"origin":"$origin","sha256":"$sha","trustedAt":$at}"""
    private fun doc(entries: List<String>, version: String = "1") = """{"version":$version,"pins":[${entries.joinToString(",")}]}"""
    private fun doc(vararg entries: String, version: String = "1") = doc(entries.toList(), version)

    // ---- round trip ----

    @Test fun trustPersistsAndReloads() {
        val s = store()
        assertNull(s.pin(a))
        assertTrue(s.trust(a, fa))
        assertEquals(fa, s.pin(a))
        val again = store()
        assertEquals(fa, again.pin(a))
        assertEquals(listOf(CertPins.Pin(a, fa, now)), again.all())
        assertEquals("""{"version":1,"pins":[{"origin":"https://ha.example.com:8123","sha256":"$fa","trustedAt":1797000000000}]}""", file.readText())
    }

    @Test fun theFileIsInTheConsentDirectory() {
        assertEquals("cert-pins.json", CertPins.FILE)
        store().trust(a, fa)
        assertEquals(setOf("cert-pins.json"), dir.list()!!.toSet())
    }

    @Test fun severalOriginsAreKeptSortedAndIndependent() {
        val s = store()
        s.trust(a, fa); s.trust(b, fb)
        assertEquals(listOf(b, a).sorted(), store().all().map { it.origin })
        assertEquals(fa, store().pin(a)); assertEquals(fb, store().pin(b))
    }

    @Test fun rePinReplacesTheOldDigestAndItsTime() {
        val s = store(); s.trust(a, fa)
        now += 5_000
        assertTrue(s.trust(a, fb))
        val again = store()
        assertEquals(fb, again.pin(a))
        assertEquals(listOf(CertPins.Pin(a, fb, now)), again.all())
    }

    @Test fun trustingTheSameDigestAgainChangesNothing() {
        val s = store(); s.trust(a, fa)
        val v = s.version.value; val text = file.readText()
        now += 5_000
        assertTrue(s.trust(a, fa.lowercase()))
        assertEquals(v, s.version.value); assertEquals(text, file.readText())
    }

    @Test fun forgetRemovesItInMemoryAndOnDisk() {
        val s = store(); s.trust(a, fa); s.trust(b, fb)
        assertTrue(s.forget(a)); assertFalse(s.forget(a))
        assertNull(s.pin(a))
        assertNull(store().pin(a)); assertEquals(fb, store().pin(b))
        assertTrue(s.forget(b))
        assertTrue(store().all().isEmpty())
        assertEquals("""{"version":1,"pins":[]}""", file.readText())
    }

    @Test fun originsAreMatchedByTheirCanonicalSpelling() {
        val s = store()
        assertTrue(s.trust("https://HA.Example.com", fa))            // default port made explicit, host lowercased
        assertEquals(fa, s.pin("https://ha.example.com:443/"))
        assertEquals(fa, store().pin("https://ha.example.com"))
        assertEquals(listOf("https://ha.example.com:443"), store().all().map { it.origin })
        assertNull(s.pin("https://ha.example.com:8123"))              // another port is another origin
        assertTrue(s.forget("HTTPS://ha.example.com:443"))
        assertNull(store().pin("https://ha.example.com"))
    }

    @Test fun aLowercaseDigestIsStoredUppercase() {
        val s = store(); assertTrue(s.trust(a, fa.lowercase()))
        assertEquals(fa, store().pin(a))
    }

    @Test fun trustRefusesHttpNonOriginsAndBadDigests() {
        val s = store()
        assertFalse(s.trust("http://ha.example.com:8123", fa))
        assertFalse(s.trust("ftp://ha.example.com", fa))
        assertFalse(s.trust("ha.example.com", fa))
        assertFalse(s.trust("https://ha.example.com/path", fa))
        assertFalse(s.trust(a, fa.dropLast(1)))
        assertFalse(s.trust(a, fa + "0"))
        assertFalse(s.trust(a, CertFingerprint.display(fa)!!))         // colons are for display only
        assertFalse(s.trust(a, "G" + fa.drop(1)))
        assertFalse(s.trust(a, ""))
        assertTrue(s.all().isEmpty())
        assertFalse(file.exists())
        assertEquals(0, s.version.value)
        assertNull(s.pin("http://ha.example.com:8123"))
    }

    @Test fun theVersionBumpsOnEveryChangeOnly() {
        val s = store(); val v0 = s.version.value
        s.trust(a, fa); val v1 = s.version.value; assertTrue(v1 > v0)
        s.trust(a, fa); assertEquals(v1, s.version.value)
        s.trust(a, fb); val v2 = s.version.value; assertTrue(v2 > v1)
        s.forget(b); assertEquals(v2, s.version.value)
        s.forget(a); assertTrue(s.version.value > v2)
    }

    @Test fun inMemoryWhenThereIsNoDirectory() {
        val s = CertPins(null) { now }
        assertTrue(s.trust(a, fa)); assertEquals(fa, s.pin(a)); assertTrue(s.forget(a)); assertNull(s.pin(a))
    }

    // ---- atomic write ----

    @Test fun writesLeaveNoTempFileBehind() {
        val s = store(); s.trust(a, fa); s.trust(b, fb); s.forget(a)
        assertEquals(setOf("cert-pins.json"), dir.list()!!.toSet())
    }

    @Test fun aStaleTempFileIsReplacedAndNeverRead() {
        dir.mkdirs(); File(dir, "cert-pins.json.tmp").writeText(doc(entry(b, fb)))   // a crash mid-write
        val s = store()
        assertNull(s.pin(b))
        s.trust(a, fa)
        assertEquals(fa, store().pin(a)); assertNull(store().pin(b))
        assertEquals(setOf("cert-pins.json"), dir.list()!!.toSet())
    }

    @Test fun aFailedWriteKeepsTheOldFileWholeAndCleansUpTheTempFile() {
        val s = store(); s.trust(a, fa)
        val before = file.readText()
        // The temp path is a non-empty directory, so the temp file can't be written.
        val blocker = File(dir, "cert-pins.json.tmp"); blocker.mkdir(); File(blocker, "x").writeText("x")
        s.trust(b, fb)
        assertEquals(fb, s.pin(b))                       // kept in memory
        assertEquals(before, file.readText())           // the file on disk is still the old, whole one
        assertEquals(fa, store().pin(a)); assertNull(store().pin(b))
        assertTrue(blocker.isDirectory)
        File(blocker, "x").delete(); blocker.delete()
        s.trust(b, fb)                                  // the next change retries
        assertEquals(fb, store().pin(b)); assertEquals(fa, store().pin(a))
        assertEquals(setOf("cert-pins.json"), dir.list()!!.toSet())
    }

    @Test fun aTempFileLeftByAFailedRenameIsCleanedUp() {
        dir.mkdirs(); file.mkdir(); File(file, "x").writeText("x")     // a non-empty directory in the file's place: rename fails
        val s = store()
        assertTrue(s.trust(a, fa))
        assertEquals(fa, s.pin(a))                                     // kept in memory
        assertEquals(setOf("cert-pins.json"), dir.list()!!.toSet())    // the written temp file is removed
    }

    @Test fun writesReplaceTheFileByRenameInsteadOfOverwritingItInPlace() {
        // Grace's M1 nit (M09): a second hard link to the old file keeps the old inode. A rename puts a new inode at the
        // file's name and leaves the old inode alone; writing the target in place would change the linked copy too.
        val s = store(); s.trust(a, fa)
        val before = file.readText()
        val witness = File(dir, "witness.link")
        java.nio.file.Files.createLink(witness.toPath(), file.toPath())
        assertEquals(before, witness.readText())
        s.trust(b, fb)
        assertTrue(file.readText().contains(fb))
        assertEquals("the old inode was not written in place", before, witness.readText())
        val witness2 = File(dir, "witness2.link")
        java.nio.file.Files.createLink(witness2.toPath(), file.toPath())
        val before2 = file.readText()
        s.forget(a)
        assertFalse(file.readText().contains(fa))
        assertEquals("forget also replaces by rename", before2, witness2.readText())
    }

    @Test fun anUnwritableDirectoryKeepsThePinInMemory() {
        val blocked = File(tmp.root, "file"); blocked.writeText("x")
        val s = CertPins(File(blocked, "consent")) { now }
        assertTrue(s.trust(a, fa)); assertEquals(fa, s.pin(a))
        assertEquals("x", blocked.readText())
    }

    // ---- fail closed ----

    private fun assertPinsNothing(text: String) {
        write(text)
        val s = store()
        assertTrue("pins nothing: $text", s.all().isEmpty())
        assertNull(s.pin(a)); assertNull(s.pin(b))
    }

    @Test fun aMissingFilePinsNothing() {
        assertTrue(store().all().isEmpty()); assertNull(store().pin(a))
        assertFalse(file.exists())
    }

    @Test fun anEmptyOrCorruptFilePinsNothing() {
        for (t in listOf("", "   ", "{not json", """{"version":1,"pins":[""", "null", "[]", "42", "\"text\"",
            """{"version":1}""", """{"pins":[${entry(a, fa)}]}""", """{"version":1,"pins":{}}""", """{"version":1,"pins":null}"""))
            assertPinsNothing(t)
    }

    @Test fun validJsonFollowedByTrailingGarbagePinsNothing() {
        // Grace's M1 nit: a whole, valid document with anything after it is a broken file.
        val good = doc(entry(a, fa))
        assertEquals(fa, run { write(good); store().pin(a) })
        for (tail in listOf(" x", "}", "{}", "\u0000", "\n[]", " // comment", ",")) assertPinsNothing(good + tail)
        assertPinsNothing(good + good)
    }

    @Test fun anUnknownVersionPinsNothing() {
        for (v in listOf("2", "0", "-1", "1.0", "\"1\"", "null", "true")) assertPinsNothing(doc(entry(a, fa), version = v))
        write(doc(entry(a, fa))); assertEquals(fa, store().pin(a))
    }

    @Test fun aDirectoryInPlaceOfTheFilePinsNothing() {
        dir.mkdirs(); file.mkdir()
        assertTrue(store().all().isEmpty())
    }

    @Test fun anUnreadableFilePinsNothing() {
        write(doc(entry(a, fa)))
        assumeTrue(file.setReadable(false, false) && !file.canRead())
        try { assertTrue(store().all().isEmpty()); assertNull(store().pin(a)) } finally { file.setReadable(true, false) }
    }

    @Test fun aBrokenFileIsLeftAsItIsUntilTheNextChange() {
        write("{not json")
        val s = store(); assertTrue(s.all().isEmpty())
        assertEquals("{not json", file.readText())
        s.trust(a, fa)
        assertEquals(fa, store().pin(a))
    }

    @Test fun aBadEntryIsIgnoredOnItsOwnAndTheOthersStay() {
        val bad = listOf(
            entry("https://HA.example.com:8123", fb),                  // not canonical: uppercase host
            entry("https://status.example.com", fb),                   // not canonical: default port missing
            entry("https://status.example.com:443/", fb),              // not canonical: trailing slash
            entry("http://nas.example:80", fb),                        // never for http
            entry("nas.example", fb),
            entry(b, fb.lowercase()),                                  // disk form is uppercase
            entry(b, fb.dropLast(1)),
            entry(b, fb + "A"),
            entry(b, CertFingerprint.display(fb)!!),
            entry(b, "Z" + fb.drop(1)),
            """{"origin":"$b","sha256":123}""",
            """{"origin":5,"sha256":"$fb"}""",
            """{"origin":"$b"}""",
            """{"sha256":"$fb"}""",
            "\"$b\"", "7", "null", "[]",
        )
        for (e in bad) {
            write(doc(entry(a, fa), e))
            val s = store()
            assertEquals("good entry kept beside $e", fa, s.pin(a))
            assertEquals("only the good entry: $e", listOf(a), s.all().map { it.origin })
        }
    }

    @Test fun anHttpOriginEntryNeverPinsEvenWhenAskedAsHttps() {
        write(doc(entry("http://ha.example.com:8123", fa)))
        assertNull(store().pin(a)); assertNull(store().pin("http://ha.example.com:8123"))
    }

    @Test fun aDuplicateOriginPinsNothingForThatOrigin() {
        write(doc(entry(a, fa), entry(b, fb), entry(a, fc)))
        val s = store()
        assertNull(s.pin(a)); assertEquals(fb, s.pin(b))
        write(doc(entry(a, fa), entry(a, fa)))                          // even when the duplicates agree
        assertNull(store().pin(a))
        write(doc(entry(a, fa), entry(a, fc), entry(a, fb), entry(b, fb)))
        assertNull(store().pin(a)); assertEquals(fb, store().pin(b))
    }

    @Test fun trustedAtIsInformationalOnly() {
        for (at in listOf("\"soon\"", "null", "1.5")) {
            write(doc(entry(a, fa, at)))
            assertEquals(fa, store().pin(a)); assertEquals(0L, store().all().single().trustedAt)
        }
        write("""{"version":1,"pins":[{"origin":"$a","sha256":"$fa"}]}""")
        assertEquals(fa, store().pin(a))
    }

    // ---- backup ----

    @Test fun theConsentDirectoryIsExcludedFromBackupAndTransfer() {
        val res = File(System.getProperty("repoRoot")!!, "app/src/main")
        val rules = File(res, "res/xml/data_extraction_rules.xml").readText()
        for (section in listOf("cloud-backup", "device-transfer")) {
            val body = rules.substringAfter("<$section>").substringBefore("</$section>")
            assertTrue(section, body.contains("""<exclude domain="file" path="consent/" />"""))
        }
        val manifest = File(res, "AndroidManifest.xml").readText()
        assertTrue(manifest.contains("""android:allowBackup="false""""))
        assertTrue(manifest.contains("""android:dataExtractionRules="@xml/data_extraction_rules""""))
    }

    // ---- digest and formatting (§8.6) ----

    private fun leaf(): X509Certificate = CertificateFactory.getInstance("X.509")
        .generateCertificate(ByteArrayInputStream(Base64.getDecoder().decode(CERT_DER))) as X509Certificate

    @Test fun theDigestIsTheSha256OfTheWholeLeafCertificate() {
        // openssl x509 -in cert.pem -fingerprint -sha256
        assertEquals(fa, CertFingerprint.of(leaf()))
        assertEquals(fa, CertFingerprint.ofDer(leaf().encoded))
        assertEquals(fc, CertFingerprint.ofDer(ByteArray(0)))
        assertEquals(fb, CertFingerprint.ofDer("abc".toByteArray()))
    }

    @Test fun displayIsColonSeparatedUppercasePairs() {
        assertEquals("7E:6E:2B:65:9A:5C:8C:45:19:B7:FB:40:F9:FF:81:32:A7:B5:28:84:74:1B:48:D2:61:64:AF:B7:6E:2D:C2:C1",
            CertFingerprint.display(fa))
        assertEquals(CertFingerprint.display(fa), CertFingerprint.display(fa.lowercase()))
        assertEquals(32, CertFingerprint.display(fa)!!.split(":").size)
        assertTrue(CertFingerprint.display(fa)!!.split(":").all { it.length == 2 })
    }

    @Test fun spokenIsSpaceSeparatedCharactersInCommaSeparatedPairs() {
        assertEquals("7 E, 6 E, 2 B, 6 5, 9 A, 5 C, 8 C, 4 5, 1 9, B 7, F B, 4 0, F 9, F F, 8 1, 3 2, " +
            "A 7, B 5, 2 8, 8 4, 7 4, 1 B, 4 8, D 2, 6 1, 6 4, A F, B 7, 6 E, 2 D, C 2, C 1", CertFingerprint.spoken(fa))
        assertEquals(CertFingerprint.spoken(fa), CertFingerprint.spoken(fa.lowercase()))
        assertFalse(CertFingerprint.spoken(fa)!!.contains(":"))
    }

    @Test fun formattingRefusesAnythingThatIsNotADigest() {
        for (bad in listOf("", fa.dropLast(1), fa + "0", "G" + fa.drop(1), CertFingerprint.display(fa)!!, " $fa")) {
            assertNull(bad, CertFingerprint.display(bad)); assertNull(bad, CertFingerprint.spoken(bad)); assertNull(bad, CertFingerprint.normalize(bad))
        }
        assertTrue(CertFingerprint.isStored(fa)); assertFalse(CertFingerprint.isStored(fa.lowercase()))
    }

    companion object {
        /** A self-signed test certificate for CN=ha.example.com (EC P-256), DER, base64. */
        const val CERT_DER = "MIIBhzCCAS2gAwIBAgIUB9VPalQA2aEV9BLFZVLJQiexHqkwCgYIKoZIzj0EAwIwGTEXMBUGA1UEAwwOaGEuZXhhbXBsZS5jb20wHhcNMjYxMjIxMDIzMjA3WhcNMzYxMjE4MDIzMjA3WjAZMRcwFQYDVQQDDA5oYS5leGFtcGxlLmNvbTBZMBMGByqGSM49AgEGCCqGSM49AwEHA0IABGjpafBwYAX2P34m862nUuyJrKwcvanng3+ZdnjZ9B68T1j4NXtV8x7lNi8WvWNaQ+My62NlpU0TudE0aimJY7+jUzBRMB0GA1UdDgQWBBTMdSoGJ9YYq+Akm4cQbOzCKNMMxTAfBgNVHSMEGDAWgBTMdSoGJ9YYq+Akm4cQbOzCKNMMxTAPBgNVHRMBAf8EBTADAQH/MAoGCCqGSM49BAMCA0gAMEUCIQCAt0yIUfXoR+mIVNu+NmMdjMYa3XJVJxLi/WWhUJhKjwIgZHhLaTGDlcen0vcQ73ugkapRTvS+PGOwVrWrvo2RtR8="
    }
}
