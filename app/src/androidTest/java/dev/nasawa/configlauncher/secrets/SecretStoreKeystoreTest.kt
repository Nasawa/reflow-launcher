package dev.nasawa.configlauncher.secrets

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.ConfigLauncherApp
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.KeyStore

/**
 * #366 RW-7, reflow-widgets.md §6.1 (Grace: the emulator checks the Keystore wrap). The JVM tests use a software
 * cipher because Robolectric has no AndroidKeyStore; this runs the real [KeystoreCipher] and store on a device.
 * It uses its own alias and folder, never the app's. Values are made-up markers.
 */
@RunWith(AndroidJUnit4::class)
class SecretStoreKeystoreTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val alias = "reflow.test.instrumented"
    private val dir = File(ctx.cacheDir, "secrets-instrumented")
    private val marker = "zq9-marker-value-48151623"
    private val ha = "https://ha.example.com"

    private fun dropKey() { KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.let { if (it.containsAlias(alias)) it.deleteEntry(alias) } }

    @Before fun clean() { dropKey(); dir.deleteRecursively() }
    @After fun cleanUp() { dropKey(); dir.deleteRecursively() }

    @Test fun theKeystoreSealsAndOpensAndBindsTheAad() {
        val c = KeystoreCipher(alias)
        val sealed = c.seal(marker.toByteArray(), "aad-1".toByteArray())
        assertFalse(String(sealed, Charsets.ISO_8859_1).contains(marker))
        assertEquals(marker, String(c.open(sealed, "aad-1".toByteArray())!!))
        assertNull(c.open(sealed, "aad-2".toByteArray()))
        assertNull(c.open(sealed.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }, "aad-1".toByteArray()))
        // Two seals of one value differ (random IV), so equal secrets don't show as equal files.
        assertFalse(sealed.contentEquals(c.seal(marker.toByteArray(), "aad-1".toByteArray())))
    }

    /**
     * #396 follow-up (device-only; a JVM test can't, there is no fake Keystore and an invalidated key can't be made on demand). What
     * `open` does on `KeyPermanentlyInvalidatedException`: the dead alias is deleted, so the next seal makes a fresh key and opens again.
     */
    // The `KeyPermanentlyInvalidatedException` catch inside `open()` itself is DEVICE-ONLY and has no automated test (#401 nit): this key has no user-auth gate, so nothing
    // on a device or emulator can invalidate it on demand (that needs a lock-screen change on an auth-bound key), and the JVM has no AndroidKeyStore to fake. The branch is
    // three lines (discardDeadKey, then KeyLostException); this test covers discardDeadKey. The rest of the branch is not covered by any automated test.
    @Test fun discardingADeadKeyLetsTheNextSealMakeAFreshOne() {
        val c = KeystoreCipher(alias)
        val old = c.seal(marker.toByteArray(), "aad".toByteArray())
        assertFalse(c.keyIsGone())
        c.discardDeadKey()
        assertTrue(c.keyIsGone())
        val fresh = c.seal(marker.toByteArray(), "aad".toByteArray())          // makes a new key instead of failing on the old alias
        assertFalse(c.keyIsGone())
        assertEquals(marker, String(c.open(fresh, "aad".toByteArray())!!))
        assertNull(c.open(old, "aad".toByteArray()))                           // what the old key sealed stays unopenable
        c.discardDeadKey(); c.discardDeadKey()                                 // nothing to delete: fine
    }

    @Test fun theKeyCantBeReadOut() {
        KeystoreCipher(alias).seal(byteArrayOf(1), byteArrayOf())
        val key = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.getKey(alias, null) as javax.crypto.SecretKey
        assertNull("not extractable", key.encoded)
    }

    @Test fun theStoreRoundTripsWritesNoPlaintextAndFailsClosedAcrossOrigins() {
        val s = SecretStore(dir, KeystoreCipher(alias))
        assertEquals(SecretStore.PutResult.Saved, s.put("ha", ha, marker))
        assertEquals(marker, s.get("ha", "HTTPS://HA.EXAMPLE.COM:443/")?.reveal())
        assertNull(s.get("ha", "http://ha.example.com"))
        assertNull(s.getForUrl("ha", "https://evil.example/x"))
        assertTrue(dir.listFiles().orEmpty().none { String(it.readBytes(), Charsets.ISO_8859_1).contains(marker) })
        assertEquals(SecretStore.PutResult.Saved, s.put("ha", ha, "second-marker"))
        assertEquals(1, dir.listFiles().orEmpty().size)
        assertEquals("second-marker", SecretStore(dir, KeystoreCipher(alias)).get("ha", ha)?.reveal())   // a new store object, same key
    }

    @Test fun aLostKeyReadsAsMissingAndANewValueCanBeEntered() {
        val s = SecretStore(dir, KeystoreCipher(alias))
        s.put("ha", ha, marker)
        dropKey()                                           // the device lost or reset the key
        assertNull(s.get("ha", ha))
        assertTrue(dir.listFiles().orEmpty().isEmpty())     // swept on the failed read, not left behind
        assertEquals(SecretStore.PutResult.Saved, s.put("ha", ha, "entered-again"))
        assertEquals("entered-again", s.get("ha", ha)?.reveal())
    }

    @Test fun aLostKeyIsNotReportedByHasOrRefsSoTheCardAsksAgain() {
        val s = SecretStore(dir, KeystoreCipher(alias))
        assertEquals(SecretStore.PutResult.Saved, s.put("ha", ha, marker))
        assertTrue(s.has("ha", ha)); assertEquals(1, s.refs().size)
        dropKey()                                           // delete the key alias: the device lost or reset it
        assertNull(s.get("ha", ha))
        assertFalse(s.has("ha", ha))
        assertFalse(s.isRejected("ha", ha))
        assertTrue(s.refs().isEmpty())
        assertTrue(dir.listFiles().orEmpty().isEmpty())     // the key is definitively gone, so the dead record was swept (#397)
        val fresh = SecretStore(dir, KeystoreCipher(alias)) // a new store object, a new key made on first use
        assertFalse(fresh.has("ha", ha)); assertTrue(fresh.refs().isEmpty())
        assertEquals(SecretStore.PutResult.Saved, fresh.put("ha", ha, "entered-again"))
        assertTrue(fresh.has("ha", ha)); assertEquals(listOf(SecretStore.Ref("ha", "https://ha.example.com:443")), fresh.refs())
    }

    @Test fun theAppStoreIsTheRealOneInFilesDirSecrets() {
        val app = ctx.applicationContext as ConfigLauncherApp
        assertTrue(app.secrets.cipher is KeystoreCipher)
    }
}
