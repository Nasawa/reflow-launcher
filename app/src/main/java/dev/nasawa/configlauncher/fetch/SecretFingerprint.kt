package dev.nasawa.configlauncher.fetch

import dev.nasawa.configlauncher.secrets.AuthPlacement
import dev.nasawa.configlauncher.secrets.SecretValue
import java.nio.ByteBuffer
import java.security.MessageDigest

/**
 * SHA-256 of the resolved secret values for a source, in `auth` order. Compared in memory only: never logged, never
 * part of [SourceFetcher.SourceRequest.toString], never printed in tests. A missing value is hashed as absent, so
 * entering or replacing a secret changes the digest and the 60 s floor starts over.
 */
internal object SecretFingerprint {
    fun of(auth: List<AuthPlacement.Auth>, url: String, get: ((name: String, url: String) -> SecretValue?)?): ByteArray {
        if (get == null || auth.isEmpty()) return ByteArray(0)
        val md = MessageDigest.getInstance("SHA-256")
        for (a in auth) {
            put(md, a.secret.toByteArray(Charsets.UTF_8))
            val v = get(a.secret, url)
            if (v == null) {
                md.update(0)
            } else {
                md.update(1)
                put(md, v.reveal().toByteArray(Charsets.UTF_8))
            }
        }
        return md.digest()
    }

    private fun put(md: MessageDigest, bytes: ByteArray) {
        md.update(ByteBuffer.allocate(4).putInt(bytes.size).array())
        md.update(bytes)
    }
}
