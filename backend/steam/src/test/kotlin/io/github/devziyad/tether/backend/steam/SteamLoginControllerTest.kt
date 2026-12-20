// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.backend.steam

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Everything here is synthetic: made-up names, ids and tokens. No Steam connection is made.
class SteamLoginControllerTest {
    private val session = SteamSession("example-account", 1234L, "example-refresh-token")

    private class FakeVault(
        var stored: SteamSession? = null,
    ) : SteamTokenVault {
        override suspend fun save(session: SteamSession) {
            stored = session
        }

        override suspend fun load() = stored

        override suspend fun clear() {
            stored = null
        }
    }

    private class FakeAuth : SteamAuthPort {
        var qr: suspend ((String) -> Unit) -> SteamSession = { throw SteamAuthException(SteamAuthFailure.UNAVAILABLE) }
        var password: suspend (String, String, suspend (GuardRequest) -> String?) -> SteamSession =
            { _, _, _ -> throw SteamAuthException(SteamAuthFailure.UNAVAILABLE) }
        var revokeError: IOException? = null
        val revoked = ArrayList<SteamSession>()

        override suspend fun signInWithQr(onChallenge: (String) -> Unit) = qr(onChallenge)

        override suspend fun signInWithPassword(
            accountName: String,
            password: String,
            guard: suspend (GuardRequest) -> String?,
        ) = password(accountName, password, guard)

        override suspend fun revoke(session: SteamSession) {
            revokeError?.let { throw it }
            revoked += session
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val auth = FakeAuth()
    private val vault = FakeVault()
    private val controller = SteamLoginController(auth, vault, scope)

    @AfterEach
    fun cleanUp() {
        scope.cancel()
    }

    private fun awaitState(matches: (LoginState) -> Boolean): LoginState =
        runBlocking { withTimeout(5_000) { controller.state.first(matches) } }

    @Test
    fun `qr login shows each challenge, then signs in and keeps the session`() {
        val approve = CompletableDeferred<Unit>()
        auth.qr = { show ->
            show("https://example.invalid/qr/1")
            show("https://example.invalid/qr/2")
            approve.await()
            session
        }
        controller.startQr()
        assertEquals(LoginState.ShowingQr("https://example.invalid/qr/2"), awaitState { it is LoginState.ShowingQr })
        approve.complete(Unit)
        assertEquals(LoginState.SignedIn("example-account"), awaitState { it is LoginState.SignedIn })
        assertEquals(session, vault.stored)
    }

    @Test
    fun `a wrong guard code asks again and the password never appears in a state`() {
        val seen = ArrayList<LoginState>()
        auth.password = { _, _, guard ->
            val first = guard(GuardRequest(GuardKind.EMAIL_CODE, rejectedBefore = false))
            val second = guard(GuardRequest(GuardKind.EMAIL_CODE, rejectedBefore = first != "right"))
            if (second == "right") session else throw SteamAuthException(SteamAuthFailure.GUARD_REJECTED)
        }
        controller.startPassword("example-account", "example-password-do-not-log")
        assertEquals(
            GuardRequest(GuardKind.EMAIL_CODE, false),
            (
                awaitState {
                    it is LoginState.NeedsGuard
                } as LoginState.NeedsGuard
            ).request,
        )
        seen += controller.state.value
        controller.submitGuardCode("wrong")
        val again = awaitState { it is LoginState.NeedsGuard && it.request.rejectedBefore } as LoginState.NeedsGuard
        seen += again
        controller.submitGuardCode("right")
        seen += awaitState { it is LoginState.SignedIn }
        assertTrue(seen.none { it.toString().contains("example-password-do-not-log") })
        assertEquals(session, vault.stored)
    }

    @Test
    fun `a device confirmation shows no code prompt`() {
        val approve = CompletableDeferred<String?>()
        auth.password = { _, _, guard ->
            assertEquals("", guard(GuardRequest(GuardKind.DEVICE_CONFIRMATION, rejectedBefore = false)))
            approve.await()
            session
        }
        controller.startPassword("example-account", "example-password")
        assertEquals(LoginState.Working, controller.state.value)
        approve.complete(null)
        awaitState { it is LoginState.SignedIn }
    }

    @Test
    fun `failures reach the screen as a reason and save nothing`() {
        auth.password = { _, _, _ -> throw SteamAuthException(SteamAuthFailure.BAD_CREDENTIALS) }
        controller.startPassword("example-account", "example-password")
        assertEquals(LoginState.Failed(SteamAuthFailure.BAD_CREDENTIALS), awaitState { it is LoginState.Failed })
        assertNull(vault.stored)

        auth.qr = { throw IOException("network down") }
        controller.startQr()
        assertEquals(
            LoginState.Failed(SteamAuthFailure.UNAVAILABLE, "IOException: network down"),
            awaitState {
                it is LoginState.Failed &&
                    it.reason == SteamAuthFailure.UNAVAILABLE
            },
        )
        assertNull(vault.stored)
    }

    @Test
    fun `cancelling an open guard prompt or a qr login goes back to idle and saves nothing`() {
        auth.password = { _, _, guard ->
            val code = guard(GuardRequest(GuardKind.DEVICE_CODE, rejectedBefore = false))
            if (code == null) throw SteamAuthException(SteamAuthFailure.GUARD_REJECTED)
            session
        }
        controller.startPassword("example-account", "example-password")
        awaitState { it is LoginState.NeedsGuard }
        controller.cancel()
        assertEquals(LoginState.Idle, controller.state.value)

        val never = CompletableDeferred<Unit>()
        auth.qr = { show ->
            show("https://example.invalid/qr/1")
            never.await()
            session
        }
        controller.startQr()
        awaitState { it is LoginState.ShowingQr }
        controller.cancel()
        assertEquals(LoginState.Idle, controller.state.value)
        assertNull(vault.stored)
    }

    @Test
    fun `restore picks up a saved session`() {
        runBlocking { controller.restore() }
        assertEquals(LoginState.Idle, controller.state.value)
        vault.stored = session
        runBlocking { controller.restore() }
        assertEquals(LoginState.SignedIn("example-account"), controller.state.value)
    }

    @Test
    fun `sign out revokes the token and forgets it`() {
        vault.stored = session
        controller.signOut()
        assertEquals(LoginState.SignedOut(revokeFailed = false), awaitState { it is LoginState.SignedOut })
        assertEquals(listOf(session), auth.revoked)
        assertNull(vault.stored)
    }

    @Test
    fun `sign out forgets the token locally even if the revoke fails and says so`() {
        vault.stored = session
        auth.revokeError = IOException("offline")
        controller.signOut()
        assertEquals(LoginState.SignedOut(revokeFailed = true), awaitState { it is LoginState.SignedOut })
        assertNull(vault.stored)
        assertTrue(auth.revoked.isEmpty())
    }

    @Test
    fun `a session never prints its account name or token`() {
        val text = session.toString()
        assertFalse(text.contains("example-account") || text.contains("example-refresh-token"))
        assertIs<LoginState.Idle>(controller.state.value)
    }
}
