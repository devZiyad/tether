// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.backend.steam

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame

// Fakes only: no connection to Steam is made (the license reader is replaced).
class JavaSteamServicesTest {
    private class Vault(
        var session: SteamSession?,
    ) : SteamTokenVault {
        override suspend fun save(session: SteamSession) {
            this.session = session
        }

        override suspend fun load() = session

        override suspend fun clear() {
            session = null
        }
    }

    private val account = SteamSession("example_account", 100L, "example-token")
    private var clock = 0L
    private var reads = 0

    private fun services(vault: Vault) =
        JavaSteamServices(vault, FakePauseStore(), { clock }) {
            reads++
            SteamOwnership(it.steamId, emptyList(), emptyMap())
        }

    @Test
    fun severalPagesInARowReadTheLicensesOnce() =
        runBlocking {
            val s = services(Vault(account))
            val first = s.ownership()
            clock = 5 * 60_000L
            assertSame(first, s.ownership())
            assertEquals(1, reads)
        }

    @Test
    fun theAnswerIsReadAgainAfterTenMinutes() =
        runBlocking {
            val s = services(Vault(account))
            s.ownership()
            clock = 10 * 60_000L + 1
            s.ownership()
            assertEquals(2, reads)
        }

    @Test
    fun anotherAccountNeverGetsTheFirstOnesAnswer() =
        runBlocking {
            val vault = Vault(account)
            val s = services(vault)
            s.ownership()
            vault.session = SteamSession("another_account", 200L, "another-token")
            s.ownership()
            assertEquals(2, reads)
        }

    @Test
    fun afterSteamThrottlesNothingLogsOnAgainUntilThePauseIsOver() =
        runBlocking {
            val s =
                JavaSteamServices(Vault(account), FakePauseStore(), { clock }) {
                    reads++
                    throw SteamThrottledException("Steam asked Tether to slow down")
                }
            repeat(5) { assertFailsWith<SteamThrottledException> { s.ownership() } }
            assertEquals(1, reads)
            clock = 30 * 60_000L
            assertFailsWith<SteamThrottledException> { s.ownership() }
            assertEquals(2, reads)
        }

    @Test
    fun nobodySignedInMeansNoConnectionAtAll() =
        runBlocking {
            val s = services(Vault(null))
            assertNull(s.ownership())
            assertNull(s.cloud())
            assertNull(s.presence())
            assertEquals(0, reads)
        }
}
