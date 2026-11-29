package dev.nasawa.configlauncher.secrets

import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * A software AES-GCM cipher for the JVM tests. It is real authenticated encryption with the AAD in the tag (so the
 * store's keying and tamper rules are exercised for real), with a key held in the test, standing in for the Keystore
 * that Robolectric doesn't provide. [KeystoreCipher] itself is checked on an emulator (`SecretStoreKeystoreTest`) and
 * for wiring in [SecretStoreWiringTest].
 */
class TestCipher(private val key: ByteArray = ByteArray(32).also { SecureRandom().nextBytes(it) }) : SecretCipher {
    var failSeal = false
    /** Stands for a lost or reset Keystore key: every open fails, the sealed bytes are untouched. */
    var failOpen = false
    var opens = 0
        private set
    private val random = SecureRandom()

    override fun seal(plain: ByteArray, aad: ByteArray): ByteArray {
        if (failSeal) throw SecretStoreException("seal refused")
        val iv = ByteArray(12).also { random.nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        c.updateAAD(aad)
        return byteArrayOf(iv.size.toByte()) + iv + c.doFinal(plain)
    }

    override fun open(sealed: ByteArray, aad: ByteArray): ByteArray? {
        opens++
        if (failOpen) return null
        return try {
            val n = sealed[0].toInt() and 0xff
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, sealed, 1, n))
            c.updateAAD(aad)
            c.doFinal(sealed, 1 + n, sealed.size - 1 - n)
        } catch (_: Exception) { null }
    }
}
