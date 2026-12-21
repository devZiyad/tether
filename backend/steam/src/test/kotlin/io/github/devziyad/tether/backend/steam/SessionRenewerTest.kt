// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.backend.steam

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import java.util.Base64
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Synthetic tokens and accounts only: nothing here is a real token, name or id.
class SessionRenewerTest {
    private class Vault(
        var saved: SteamSession? = null,
    ) : SteamTokenVault {
        override suspend fun save(session: SteamSession) {
            saved = session
        }

        override suspend fun load(): SteamSession? = saved

        override suspend fun clear() {
            saved = null
        }
    }

    private fun token(audience: String) =
        "x." + Base64.getUrlEncoder().withoutPadding().encodeToString("""{"aud":[$audience]}""".toByteArray()) + ".y"

    private val renewable = token(""""client","web","renew","derive"""")
    private val session = SteamSession("acct", 1L, renewable, clientId = 7L)
    private var clock = 1_000_000L

    @Test
    fun aGrantedRenewalIsSavedAndKeepsTheAccountAndClientId() =
        runBlocking {
            val vault = Vault(session)
            val renewer = SessionRenewer(vault) { clock }
            val fresh = renewer.renew(session) { "new-token" }
            assertNotNull(fresh)
            assertEquals("new-token", fresh.refreshToken)
            assertEquals(7L, fresh.clientId)
            assertEquals(1L, fresh.steamId)
            assertEquals("new-token", vault.saved?.refreshToken)
        }

    @Test
    fun noNewTokenOrTheSameTokenIsNotARenewalAndNothingIsSaved() =
        runBlocking {
            val vault = Vault(session)
            assertNull(SessionRenewer(vault) { clock }.renew(session) { "" })
            assertNull(SessionRenewer(vault) { clock }.renew(session) { null })
            assertNull(SessionRenewer(vault) { clock }.renew(session) { renewable })
            assertEquals(renewable, vault.saved?.refreshToken)
        }

    @Test
    fun aTokenThatDoesNotAllowRenewalIsNeverSentToSteamForIt() =
        runBlocking {
            var asked = false
            val plain = SteamSession("acct", 1L, token(""""client","web""""))
            val renewed =
                SessionRenewer(Vault()) { clock }.renew(plain) {
                    asked = true
                    "x"
                }
            assertNull(renewed)
            assertFalse(asked)
        }

    @Test
    fun onlyOneAttemptPerGapSoARefusedRenewalIsNeverRetriedInALoop() =
        runBlocking {
            var calls = 0
            val renewer = SessionRenewer(Vault()) { clock }
            assertNull(
                renewer.renew(session) {
                    calls++
                    null
                },
            )
            assertNull(
                renewer.renew(session) {
                    calls++
                    "new"
                },
            )
            assertEquals(1, calls)
            clock += SessionRenewer.MIN_GAP_MS
            assertNotNull(
                renewer.renew(session) {
                    calls++
                    "new"
                },
            )
            assertEquals(2, calls)
        }

    @Test
    fun theClaimsSaySoWhenRenewalIsAllowed() {
        assertTrue(TokenClaims.allowsRenewal(renewable))
        assertFalse(TokenClaims.allowsRenewal(token(""""client"""")))
        assertFalse(TokenClaims.allowsRenewal("not a token"))
    }
}
