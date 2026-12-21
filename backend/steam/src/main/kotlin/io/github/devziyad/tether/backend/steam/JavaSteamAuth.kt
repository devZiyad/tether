// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.backend.steam

import `in`.dragonbra.javasteam.enums.EResult
import `in`.dragonbra.javasteam.steam.authentication.AuthPollResult
import `in`.dragonbra.javasteam.steam.authentication.AuthSession
import `in`.dragonbra.javasteam.steam.authentication.AuthSessionDetails
import `in`.dragonbra.javasteam.steam.authentication.AuthenticationException
import `in`.dragonbra.javasteam.steam.authentication.IAuthenticator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.util.Base64
import java.util.concurrent.CompletableFuture

/**
 * Steam login through JavaSteam (ADR 0007). QR login with reconnect-and-poll was exercised by the read-only session;
 * the password path and Steam Guard are written from JavaSteam's API and are **unverified** against Steam.
 *
 * Each call opens its own connection and closes it when it finishes, whatever the outcome.
 */
internal class JavaSteamAuth : SteamAuthPort {
    override suspend fun signInWithQr(onChallenge: (String) -> Unit): SteamSession =
        withLink { link ->
            val details = newDetails()
            val qr =
                link.client.authentication
                    .beginAuthSessionViaQR(details)
                    .awaitFuture()
            onChallenge(qr.challengeUrl)
            qr.challengeUrlChanged =
                `in`.dragonbra.javasteam.steam.authentication.IChallengeUrlChanged { changed ->
                    changed?.let { onChallenge(it.challengeUrl) }
                }
            val result = pollUntilApproved(link, qr)
            sessionOf(result, qr.clientID)
        }

    override suspend fun signInWithPassword(
        accountName: String,
        password: String,
        guard: suspend (GuardRequest) -> String?,
    ): SteamSession =
        withLink { link ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                val details =
                    newDetails().apply {
                        username = accountName
                        this.password = password
                        authenticator = guardBridge(scope, guard)
                    }
                val auth =
                    link.client.authentication
                        .beginAuthSessionViaCredentials(details)
                        .awaitFuture()
                val result = auth.pollingWaitForResult().awaitFuture()
                sessionOf(result, auth.clientID)
            } finally {
                scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
            }
        }

    /**
     * Would cancel this device's sign-in on Steam's side (V7): log on with the saved token, list the account's
     * sign-ins and revoke the one the token names ([TokenRevoker]). **It does not work today:** the real test on
     * 2026-12-21 showed that the token's `jti` is not a plain number, so the token cannot be matched to a listed
     * sign-in and **nothing is ever revoked**. It therefore checks the `jti` first and gives up **before connecting**,
     * so a sign-out costs no pointless Steam logon. Any failure throws, and the controller still forgets the token
     * locally and tells the user to remove the device in Steam by hand.
     */
    @Suppress("TooGenericExceptionCaught") // any failure is noted in the debug log and rethrown unchanged
    override suspend fun revoke(session: SteamSession) {
        SteamDiagnostics.note("revoke: starting, token jti is ${TokenClaims.jtiShape(session.refreshToken)}")
        if (TokenClaims.tokenId(session.refreshToken) == null) {
            SteamDiagnostics.note("revoke: skipped, the token cannot be matched to a sign-in on Steam")
            throw SteamUnavailableException("This sign-in carries no id that Tether can match on Steam")
        }
        try {
            withLink { link ->
                link.logOn(session)
                SteamDiagnostics.note("revoke: logged on")
                TokenRevoker.revoke(session, SteamTokenRegistry(link.authenticationService))
            }
            SteamDiagnostics.note("revoke: done")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SteamDiagnostics.note("revoke: failed, ${e.javaClass.simpleName}: ${e.message}")
            throw e
        }
    }

    /** Polls the same QR session, reconnecting when Steam drops the idle connection (after about 60 s). */
    private suspend fun pollUntilApproved(
        link: SteamLink,
        qr: AuthSession,
    ): AuthPollResult {
        val deadline = System.currentTimeMillis() + QR_TIMEOUT_MS
        var result: AuthPollResult? = null
        while (result == null) {
            if (System.currentTimeMillis() > deadline) throw SteamAuthException(SteamAuthFailure.TIMED_OUT)
            result = pollOnce(link, qr)
            if (result == null) delay((qr.pollingInterval * MILLIS_PER_SECOND).toLong().coerceAtLeast(MIN_POLL_MS))
        }
        return result
    }

    private suspend fun pollOnce(
        link: SteamLink,
        qr: AuthSession,
    ): AuthPollResult? {
        if (link.dropped) link.reconnect()
        return try {
            withTimeout(POLL_TIMEOUT_MS) { qr.pollAuthSessionStatus().awaitFuture() }
        } catch (
            @Suppress("SwallowedException") e: TimeoutCancellationException,
        ) {
            null // no answer in time: the next round asks again
        } catch (e: AuthenticationException) {
            throw mapped(e)
        } catch (
            @Suppress("SwallowedException") e: IOException,
        ) {
            // The connection dropped while polling: the next round reconnects and asks the same session again.
            null
        }
    }

    private suspend fun <T> withLink(block: suspend (SteamLink) -> T): T {
        val link = SteamLink()
        try {
            try {
                link.connect()
            } catch (
                @Suppress("SwallowedException") e: SteamUnavailableException,
            ) {
                throw SteamAuthException(SteamAuthFailure.UNAVAILABLE, e.message)
            }
            return try {
                block(link)
            } catch (e: AuthenticationException) {
                throw mapped(e)
            }
        } finally {
            link.finish()
        }
    }

    private fun guardBridge(
        scope: CoroutineScope,
        guard: suspend (GuardRequest) -> String?,
    ): IAuthenticator =
        object : IAuthenticator {
            override fun getDeviceCode(previousCodeWasIncorrect: Boolean) =
                ask(GuardKind.DEVICE_CODE, previousCodeWasIncorrect)

            override fun getEmailCode(
                email: String?,
                previousCodeWasIncorrect: Boolean,
            ) = ask(GuardKind.EMAIL_CODE, previousCodeWasIncorrect)

            override fun acceptDeviceConfirmation(): CompletableFuture<Boolean> {
                // Only a notification: the user approves in the Steam app and JavaSteam keeps polling.
                scope.launch { guard(GuardRequest(GuardKind.DEVICE_CONFIRMATION, false)).let { } }
                return CompletableFuture.completedFuture(true)
            }

            private fun ask(
                kind: GuardKind,
                rejectedBefore: Boolean,
            ): CompletableFuture<String> {
                val future = CompletableFuture<String>()
                scope.launch {
                    try {
                        val code = guard(GuardRequest(kind, rejectedBefore))
                        if (code == null) {
                            future.completeExceptionally(SteamAuthException(SteamAuthFailure.GUARD_REJECTED))
                        } else {
                            future.complete(code)
                        }
                    } catch (e: CancellationException) {
                        future.completeExceptionally(e)
                        throw e
                    }
                }
                return future
            }
        }

    /**
     * What every sign-in asks Steam for. **The session must be persistent**: JavaSteam's default is a temporary one,
     * whose saved token Steam accepts for the first minutes and then refuses (`AccessDenied`) although the token still
     * claims 210 days (found on a real phone: accepted at once, refused after 15 to 25 minutes, on any network).
     */
    internal fun newDetails(): AuthSessionDetails = AuthSessionDetails().apply { persistentSession = true }

    private fun sessionOf(
        result: AuthPollResult,
        clientId: Long,
    ): SteamSession = SteamSession(result.accountName, steamIdOf(result.refreshToken), result.refreshToken, clientId)

    /** The refresh token is a JWT whose `sub` claim is the SteamID64 (unverified: confirm in the first real login). */
    internal fun steamIdOf(token: String): Long {
        val payload = token.split('.').getOrNull(1) ?: return 0L
        val json =
            String(
                Base64.getUrlDecoder().decode(
                    payload.padEnd(
                        (payload.length + BASE64_BLOCK - 1) / BASE64_BLOCK * BASE64_BLOCK,
                        '=',
                    ),
                ),
            )
        return Regex("\"sub\"\\s*:\\s*\"(\\d+)\"")
            .find(json)
            ?.groupValues
            ?.get(1)
            ?.toLongOrNull() ?: 0L
    }

    private fun mapped(e: AuthenticationException): SteamAuthException =
        SteamAuthException(
            when (e.result) {
                EResult.InvalidPassword -> SteamAuthFailure.BAD_CREDENTIALS
                EResult.RateLimitExceeded, EResult.AccountLoginDeniedThrottle -> SteamAuthFailure.RATE_LIMITED
                EResult.TwoFactorCodeMismatch, EResult.InvalidLoginAuthCode -> SteamAuthFailure.GUARD_REJECTED
                EResult.AccessDenied -> SteamAuthFailure.QR_DENIED
                EResult.Timeout, EResult.Expired -> SteamAuthFailure.TIMED_OUT
                else -> SteamAuthFailure.UNAVAILABLE
            },
            null,
        )

    private companion object {
        const val QR_TIMEOUT_MS = 5 * 60_000L
        const val POLL_TIMEOUT_MS = 15_000L
        const val MIN_POLL_MS = 500L
        const val BASE64_BLOCK = 4
        const val MILLIS_PER_SECOND = 1000
    }
}
