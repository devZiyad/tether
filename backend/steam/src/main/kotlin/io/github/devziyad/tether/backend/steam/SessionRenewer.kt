// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.backend.steam

import `in`.dragonbra.javasteam.types.SteamID

/**
 * Asks Steam for a renewed refresh token for [session] (an unauthenticated service call on the connected client), or
 * null if Steam refuses or sends no new token. Needs the client to be connected; reconnects first if Steam dropped it.
 * Never throws for a refusal, so a failed renewal falls back to "sign in again".
 */
internal suspend fun SteamLink.renewedToken(session: SteamSession): String? {
    if (dropped) reconnect()
    return try {
        val result =
            client.authentication
                .generateAccessTokenForApp(SteamID(session.steamId), session.refreshToken, true)
                .awaitFuture()
        SteamDiagnostics.note("token renewal: ${if (result.refreshToken.isBlank()) "no new token" else "new token"}")
        result.refreshToken
    } catch (e: IllegalArgumentException) {
        SteamDiagnostics.note("token renewal refused: ${e.message}")
        null
    }
}

/**
 * Renews a saved sign-in whose logon Steam refused (ADR 0007, V6). A refresh token that is still inside its expiry has
 * been refused after hours; the token carries the audience `renew`, which lets Steam hand out a fresh refresh token for
 * it. The caller asks for that once, saves the result and logs on again, so a user never has to scan the QR code again
 * just because time passed.
 *
 * Guards: only a token whose audience allows renewal is tried; only one attempt per [MIN_GAP_MS] (a refused renewal is
 * never retried in a loop); a reply with no new token, or the same token back, counts as "not renewed".
 *
 * [generate] is the call to Steam (kept out of here so this logic runs against fakes): it returns the new refresh
 * token, or null/blank if Steam did not issue one.
 */
internal class SessionRenewer(
    private val vault: SteamTokenVault,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private var lastAttempt: Long? = null

    /** The renewed and saved session, or null if renewal was not tried, not possible or not granted. */
    suspend fun renew(
        old: SteamSession,
        generate: suspend (SteamSession) -> String?,
    ): SteamSession? {
        val at = now()
        val recent = lastAttempt?.let { at - it < MIN_GAP_MS } ?: false
        if (recent || !TokenClaims.allowsRenewal(old.refreshToken)) return null
        lastAttempt = at
        val token = generate(old)?.takeIf { it.isNotBlank() && it != old.refreshToken }
        return token?.let { SteamSession(old.accountName, old.steamId, it, old.clientId) }?.also { vault.save(it) }
    }

    companion object {
        const val MIN_GAP_MS: Long = 10 * 60_000L
    }
}
