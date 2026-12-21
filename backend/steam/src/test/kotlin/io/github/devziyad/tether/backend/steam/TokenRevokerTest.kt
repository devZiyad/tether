// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.backend.steam

import kotlinx.coroutines.runBlocking
import java.io.IOException
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Synthetic tokens and ids only: the payload is made up and the signature is not a real one.
class TokenRevokerTest {
    private class FakeRegistry(
        val tokens: List<RegisteredToken>,
    ) : TokenRegistry {
        val revoked = ArrayList<Pair<Long, Long>>()
        var listError: IOException? = null
        var revokeError: IOException? = null

        override suspend fun list(): List<RegisteredToken> {
            listError?.let { throw it }
            return tokens
        }

        override suspend fun revoke(
            tokenId: Long,
            steamId: Long,
        ) {
            revokeError?.let { throw it }
            revoked += tokenId to steamId
        }
    }

    private fun jwt(payload: String): String {
        val enc = Base64.getUrlEncoder().withoutPadding()
        return enc.encodeToString("""{"alg":"none"}""".toByteArray()) + "." +
            enc.encodeToString(payload.toByteArray()) + ".example-signature"
    }

    private fun session(
        payload: String = """{"jti":"4242","aud":["client"]}""",
        steamId: Long = 7656119_0000000001,
    ) = SteamSession("example-account", steamId, jwt(payload))

    @Test
    fun `revokes exactly the sign-in the token names, for the account`() {
        val registry = FakeRegistry(listOf(RegisteredToken(1), RegisteredToken(4242), RegisteredToken(9)))
        runBlocking { TokenRevoker.revoke(session(), registry) }
        assertEquals(listOf(4242L to 7656119_0000000001), registry.revoked)
    }

    @Test
    fun `revokes nothing when the list does not contain the token`() {
        val registry = FakeRegistry(listOf(RegisteredToken(1), RegisteredToken(9)))
        assertFailsWith<SteamUnavailableException> { runBlocking { TokenRevoker.revoke(session(), registry) } }
        assertTrue(registry.revoked.isEmpty())
    }

    @Test
    fun `revokes nothing when the id is listed twice`() {
        val registry = FakeRegistry(listOf(RegisteredToken(4242), RegisteredToken(4242)))
        assertFailsWith<SteamUnavailableException> { runBlocking { TokenRevoker.revoke(session(), registry) } }
        assertTrue(registry.revoked.isEmpty())
    }

    @Test
    fun `revokes nothing when the token carries no usable id`() {
        for (payload in listOf("""{"aud":["client"]}""", """{"jti":"18C3_2320D4F0_6D6B0"}""", """{"jti":"0x10"}""")) {
            val registry = FakeRegistry(listOf(RegisteredToken(16), RegisteredToken(4242)))
            assertFailsWith<SteamUnavailableException> {
                runBlocking {
                    TokenRevoker.revoke(
                        session(payload),
                        registry,
                    )
                }
            }
            assertTrue(registry.revoked.isEmpty(), "payload $payload")
        }
    }

    @Test
    fun `revokes nothing when the account id is unknown`() {
        val registry = FakeRegistry(listOf(RegisteredToken(4242)))
        assertFailsWith<IllegalArgumentException> {
            runBlocking {
                TokenRevoker.revoke(
                    session(steamId = 0),
                    registry,
                )
            }
        }
        assertTrue(registry.revoked.isEmpty())
    }

    @Test
    fun `a failing list or a refused revoke is reported, never swallowed`() {
        val unreachable = FakeRegistry(listOf(RegisteredToken(4242))).apply { listError = IOException("offline") }
        assertFailsWith<IOException> { runBlocking { TokenRevoker.revoke(session(), unreachable) } }
        val refused = FakeRegistry(listOf(RegisteredToken(4242))).apply { revokeError = IOException("refused") }
        assertFailsWith<IOException> { runBlocking { TokenRevoker.revoke(session(), refused) } }
        assertTrue(refused.revoked.isEmpty())
    }

    @Test
    fun `a token whose jti is in the real three-part form is refused before any connection`() {
        // The form seen on a real token (2026-12-21), with made-up characters. If this tried to connect it would
        // reach Steam; it must throw at once instead.
        val real = SteamSession("example-account", 7656119_0000000001, jwt("""{"jti":"1A2B_3C4D5E6F_7A8B9"}"""))
        assertFailsWith<SteamUnavailableException> { runBlocking { JavaSteamAuth().revoke(real) } }
    }

    @Test
    fun `the jti shape for the log never contains the value`() {
        val decimal = TokenClaims.jtiShape(jwt("""{"jti":"4242"}"""))
        assertEquals("decimal, 4 digits", decimal)
        val other = TokenClaims.jtiShape(jwt("""{"jti":"18C3_2320D4F0_6D6B0"}"""))
        assertTrue("part(s)" in other && "18C3" !in other && "2320D4F0" !in other, other)
        assertEquals("no jti claim", TokenClaims.jtiShape(jwt("""{"aud":["client"]}""")))
    }

    @Test
    fun `token id is read only from a plain decimal jti`() {
        assertEquals(4242L, TokenClaims.tokenId(jwt("""{"jti":"4242"}""")))
        assertNull(TokenClaims.tokenId(jwt("""{"jti":"abc"}""")))
        assertNull(TokenClaims.tokenId(jwt("""{"jti":"12345678901234567890"}""")))
        assertNull(TokenClaims.tokenId("not-a-jwt"))
    }
}
