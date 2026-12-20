// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.sync

import java.io.IOException
import java.security.GeneralSecurityException
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** A stored secret could not be decrypted (wrong key, tampered or foreign data). Never carries the plaintext. */
public class SecretCipherException(
    message: String,
    cause: Throwable? = null,
) : IOException(message, cause)

/**
 * Encrypts short secrets (the WebDAV user name and password) with AES-256-GCM.
 *
 * The [key] is supplied by the caller: on Android it is a non-exportable Android Keystore key, in tests an
 * ordinary JVM key; `javax.crypto` treats both the same. A fresh random IV is generated for every encryption by
 * the cipher itself (the Keystore refuses caller-chosen IVs). The [context] string (for example `webdav.password`)
 * is authenticated but not stored, so a ciphertext cannot be moved from one field to another.
 *
 * Token format: `v1:` + Base64(IV ‖ ciphertext ‖ tag).
 */
public class SecretCipher(
    private val key: () -> SecretKey,
) {
    public fun encrypt(
        plain: String,
        context: String,
    ): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(context.toByteArray())
        val body = cipher.doFinal(plain.toByteArray())
        return PREFIX + Base64.getEncoder().encodeToString(cipher.iv + body)
    }

    public fun decrypt(
        token: String,
        context: String,
    ): String {
        val bytes = parse(token)
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, bytes, 0, IV_BYTES))
            cipher.updateAAD(context.toByteArray())
            String(cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES))
        } catch (e: GeneralSecurityException) {
            throw SecretCipherException("Stored secret cannot be decrypted with this key", e)
        }
    }

    /** The raw IV ‖ ciphertext bytes of [token], or a [SecretCipherException] if it is not one of our tokens. */
    private fun parse(token: String): ByteArray {
        val bytes =
            if (token.startsWith(PREFIX)) {
                runCatching { Base64.getDecoder().decode(token.removePrefix(PREFIX)) }.getOrNull()
            } else {
                null
            }
        return bytes?.takeIf { it.size > IV_BYTES } ?: throw SecretCipherException("Stored secret is damaged")
    }

    private companion object {
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val PREFIX = "v1:"
        const val IV_BYTES = 12
        const val TAG_BITS = 128
    }
}
