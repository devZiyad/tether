// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.sync

import org.junit.jupiter.api.Test
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

// Throw-away keys and made-up secrets only.
class SecretCipherTest {
    private fun newKey(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    private val key = newKey()
    private val cipher = SecretCipher { key }

    @Test
    fun roundTripsIncludingUnicodeAndEmpty() {
        for (secret in listOf("hunter2", "", "pässwörd ✓ 日本語", "x".repeat(10_000))) {
            assertEquals(secret, cipher.decrypt(cipher.encrypt(secret, "ctx"), "ctx"))
        }
    }

    @Test
    fun theTokenDoesNotContainThePlaintextAndDiffersEveryTime() {
        val a = cipher.encrypt("correct horse battery staple", "ctx")
        val b = cipher.encrypt("correct horse battery staple", "ctx")
        assertTrue("correct" !in a)
        assertNotEquals(a, b, "a fresh IV is used for every encryption")
    }

    @Test
    fun aTokenCannotBeMovedToAnotherField() {
        val token = cipher.encrypt("alice", "webdav.user")
        assertFailsWith<SecretCipherException> { cipher.decrypt(token, "webdav.password") }
    }

    @Test
    fun aDifferentKeyCannotDecrypt() {
        val token = cipher.encrypt("secret", "ctx")
        assertFailsWith<SecretCipherException> { SecretCipher { newKey() }.decrypt(token, "ctx") }
    }

    @Test
    fun tamperedOrDamagedTokensFailCleanlyWithoutLeaking() {
        val token = cipher.encrypt("secret-value", "ctx")
        val flipped = token.dropLast(3) + (if (token.takeLast(3) == "AAA") "BBB" else "AAA")
        for (bad in listOf(flipped, "v1:", "v1:@@@", "v1:AAAA", "garbage", "")) {
            val e = assertFailsWith<SecretCipherException>(bad) { cipher.decrypt(bad, "ctx") }
            assertTrue("secret-value" !in e.message.orEmpty())
        }
    }
}
