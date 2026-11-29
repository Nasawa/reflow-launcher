package dev.nasawa.configlauncher.secrets

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.ConfigLauncherApp
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

/**
 * #366 RW-7: the app's store is the real one: [KeystoreCipher] over `filesDir/secrets`. Robolectric has no
 * AndroidKeyStore, so the sealing itself is checked on an emulator (`SecretStoreKeystoreTest`); here the wiring is
 * pinned, and so is the fail-closed behaviour when the Keystore can't be used: no value is written, ever.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = ConfigLauncherApp::class)
class SecretStoreWiringTest {
    private val app get() = ApplicationProvider.getApplicationContext<Application>() as ConfigLauncherApp

    @Test fun theAppStoreUsesTheKeystoreCipherInFilesDirSecrets() {
        val store = app.secrets
        assertTrue(store.cipher.javaClass.name, store.cipher is KeystoreCipher)
        assertSame(store, app.secrets)
        val dirField = SecretStore::class.java.getDeclaredField("dir").also { it.isAccessible = true }
        assertEquals(File(app.filesDir, "secrets"), dirField.get(store))
        assertEquals("reflow.secrets.v1", KeystoreCipher.ALIAS)
    }

    @Test fun withoutAUsableKeystoreNothingIsStoredAndNothingIsReturned() {
        val dir = File(app.filesDir, "secrets-wiring-probe").also { it.deleteRecursively() }
        val s = SecretStore(dir, KeystoreCipher("reflow.test.probe"))
        val r = s.put("ha", "https://ha.example.com", "zq9-marker-value")
        if (r == SecretStore.PutResult.Saved) {
            // A Robolectric with a Keystore: then the file must be sealed, and the value must read back.
            assertEquals("zq9-marker-value", s.get("ha", "https://ha.example.com")?.reveal())
            assertTrue(dir.listFiles().orEmpty().none { String(it.readBytes(), Charsets.ISO_8859_1).contains("zq9-marker-value") })
        } else {
            assertEquals(SecretStore.PutResult.Failed, r)
            assertEquals(emptyList<String>(), dir.listFiles().orEmpty().map { it.name })   // no plaintext fallback, no temp
            assertNull(s.get("ha", "https://ha.example.com"))
        }
        dir.deleteRecursively()
    }

    @Test fun theKeystoreCipherFailureNamesNoValue() {
        val c = KeystoreCipher("reflow.test.probe")
        val sealed = try { c.seal("zq9-marker-value".toByteArray(), "aad".toByteArray()) } catch (e: SecretStoreException) {
            assertFalse(e.message!!, e.message!!.contains("zq9")); return
        }
        assertNull(c.open(sealed, "other-aad".toByteArray()))      // bound to its AAD
        assertEquals("zq9-marker-value", String(c.open(sealed, "aad".toByteArray())!!))
        assertNull(c.open(byteArrayOf(), "aad".toByteArray())); assertNull(c.open(byteArrayOf(1, 2, 3), "aad".toByteArray()))
    }
}
