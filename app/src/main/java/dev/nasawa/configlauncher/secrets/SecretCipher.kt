package dev.nasawa.configlauncher.secrets

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The wrap around one secret (reflow-widgets.md §6.1): authenticated encryption with the key kept outside the
 * app's files. A seam, so the store's rules are tested on the JVM with a fake and the real Keystore one is checked
 * on an emulator. [aad] is bound into the tag: a record moved to another `(name, origin)` can't be opened.
 */
interface SecretCipher {
    /** Seals [plain]. Throws [SecretStoreException] (never carrying [plain]) when it can't. */
    fun seal(plain: ByteArray, aad: ByteArray): ByteArray

    /**
     * The plain bytes, or null on any other failure: a bad tag, another [aad], a transient or locked Keystore. Fails
     * closed. Throws [KeyLostException] only when the key is **definitively gone**, so the store can delete what it
     * will never open again (§6.3); anything less leaves the record where it is.
     */
    @Throws(KeyLostException::class)
    fun open(sealed: ByteArray, aad: ByteArray): ByteArray?

    /** True when no key exists any more (the alias is missing), so every record sealed before is unopenable. A fault reads as false. */
    fun keyIsGone(): Boolean
}

/** The wrapping key is definitively gone: its alias is missing, or it was permanently invalidated. Carries no detail. */
class KeyLostException : Exception("the Keystore key is gone")

/** A store or cipher failure. The message never holds a secret value, a name or an origin. */
class SecretStoreException(message: String) : Exception(message)

/**
 * AES-256-GCM with a key in the `AndroidKeyStore`, not extractable and used only through this class. The key is made
 * on first use, so building one touches nothing (JVM tests and app start stay free of the Keystore). No user-auth
 * gate: the launcher must fetch in the background. A key that is definitively gone (the alias is missing, or
 * `KeyPermanentlyInvalidatedException`) makes [open] throw [KeyLostException]; any other Keystore error is a failed
 * [seal] or a null [open], and the secret reads as missing for that attempt only.
 */
class KeystoreCipher(private val alias: String = ALIAS) : SecretCipher {
    /** The key if it exists; never makes one. Null when the alias is missing (definitive loss). */
    private fun existingKey(): SecretKey? {
        val ks = KeyStore.getInstance(PROVIDER).apply { load(null) }
        if (!ks.containsAlias(alias)) return null
        return ks.getKey(alias, null) as? SecretKey
    }

    /** For sealing: the key, made on first use (the store has swept what the old one sealed, see [SecretStore]). */
    private fun key(): SecretKey {
        existingKey()?.let { return it }
        val ks = KeyStore.getInstance(PROVIDER).apply { load(null) }
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER).apply { init(spec) }.generateKey()
    }

    override fun seal(plain: ByteArray, aad: ByteArray): ByteArray = try {
        val c = Cipher.getInstance(TRANSFORM)
        c.init(Cipher.ENCRYPT_MODE, key())
        c.updateAAD(aad)
        val iv = c.iv
        byteArrayOf(iv.size.toByte()) + iv + c.doFinal(plain)
    } catch (e: Exception) {
        // Not `e.message`: a provider message is not ours to repeat.
        throw SecretStoreException("the Keystore couldn't seal the value (${e.javaClass.simpleName})")
    }

    override fun open(sealed: ByteArray, aad: ByteArray): ByteArray? = try {
        if (sealed.isEmpty()) null else {
            val n = sealed[0].toInt() and 0xff
            if (n != IV_BYTES || sealed.size <= 1 + n) null else {
                val k = existingKey() ?: throw KeyLostException()          // the alias is missing: definitive
                val c = Cipher.getInstance(TRANSFORM)
                c.init(Cipher.DECRYPT_MODE, k, GCMParameterSpec(TAG_BITS, sealed, 1, n))
                c.updateAAD(aad)
                c.doFinal(sealed, 1 + n, sealed.size - 1 - n)
            }
        }
    } catch (e: KeyLostException) { throw e
    } catch (_: KeyPermanentlyInvalidatedException) { discardDeadKey(); throw KeyLostException()   // definitive too
    } catch (_: Exception) { null }                                              // anything else: keep the record, missing for now

    /**
     * A permanently invalidated key stays in the Keystore under its alias, so [key] would hand the dead key back to every later
     * [seal] and they would all fail. Deleting the alias lets the next seal make a fresh key; the store sweeps what the dead one sealed
     * when it sees [KeyLostException]. A fault here is ignored: the next read finds the key still dead and tries again.
     */
    internal fun discardDeadKey() {
        try { KeyStore.getInstance(PROVIDER).apply { load(null) }.let { if (it.containsAlias(alias)) it.deleteEntry(alias) } } catch (_: Exception) {}
    }

    override fun keyIsGone(): Boolean = try {
        !KeyStore.getInstance(PROVIDER).apply { load(null) }.containsAlias(alias)
    } catch (_: Exception) { false }

    companion object {
        const val PROVIDER = "AndroidKeyStore"
        /** One key for the whole store; the record's own tag is bound to its `(name, origin)` by the AAD. */
        const val ALIAS = "reflow.secrets.v1"
        private const val TRANSFORM = "AES/GCM/NoPadding"
        private const val IV_BYTES = 12
        private const val TAG_BITS = 128
    }
}
