package dev.nasawa.configlauncher.secrets

import android.security.keystore.KeyGenParameterSpec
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

    /** The plain bytes, or null on any failure: a bad tag, another [aad], a lost key. Fails closed, never throws. */
    fun open(sealed: ByteArray, aad: ByteArray): ByteArray?
}

/** A store or cipher failure. The message never holds a secret value, a name or an origin. */
class SecretStoreException(message: String) : Exception(message)

/**
 * AES-256-GCM with a key in the `AndroidKeyStore`, not extractable and used only through this class. The key is made
 * on first use, so building one touches nothing (JVM tests and app start stay free of the Keystore). No user-auth
 * gate: the launcher must fetch in the background. Keystore errors (a key the device lost, a provider fault) surface
 * as a failed [seal] or a null [open], and the secret then reads as missing, so the user is asked again.
 */
class KeystoreCipher(private val alias: String = ALIAS) : SecretCipher {
    private fun key(): SecretKey {
        val ks = KeyStore.getInstance(PROVIDER).apply { load(null) }
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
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
                val c = Cipher.getInstance(TRANSFORM)
                c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, sealed, 1, n))
                c.updateAAD(aad)
                c.doFinal(sealed, 1 + n, sealed.size - 1 - n)
            }
        }
    } catch (_: Exception) { null }

    companion object {
        const val PROVIDER = "AndroidKeyStore"
        /** One key for the whole store; the record's own tag is bound to its `(name, origin)` by the AAD. */
        const val ALIAS = "reflow.secrets.v1"
        private const val TRANSFORM = "AES/GCM/NoPadding"
        private const val IV_BYTES = 12
        private const val TAG_BITS = 128
    }
}
