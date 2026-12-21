// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.backend.steam

/** One sign-in (refresh token) Steam lists for the account: its id, never its text. */
internal data class RegisteredToken(
    val tokenId: Long,
    /** Steam says this sign-in is connected right now. Only counted in the debug log, never used to choose. */
    val loggedIn: Boolean = false,
)

/** The account's list of sign-ins on Steam's side. The JavaSteam implementation is [SteamTokenRegistry]. */
internal interface TokenRegistry {
    /** Every active sign-in of the signed-in account. Throws if Steam cannot answer. */
    suspend fun list(): List<RegisteredToken>

    /** Revokes the sign-in with [tokenId] for [steamId]. Throws if Steam refuses. */
    suspend fun revoke(
        tokenId: Long,
        steamId: Long,
    )
}

/**
 * Cancels Tether's own sign-in on Steam's side (V7, ADR 0007), and **only** that one.
 *
 * Tether's token is identified by the id inside the token itself ([TokenClaims.tokenId]) and revoked only if exactly
 * one listed sign-in has that id. When the token carries no usable id, or the list does not contain it exactly once,
 * **nothing is revoked** and an exception says so: guessing could cancel the PC client's or the phone app's
 * sign-in, which is worse than leaving ours to be removed by hand. The caller (`SteamLoginController.signOut`)
 * forgets the token locally whatever happens here and tells the user to remove the device in Steam's security
 * settings.
 *
 * **The matching rule does not work (real test, 2026-12-21):** the token's `jti` is not a plain number (it has three
 * `_`-separated parts), so [TokenClaims.tokenId] gives null and **nothing is ever revoked**. How that `jti` relates to
 * Steam's numeric token id is unknown. A new rule must be proven on a test account before it replaces this one.
 */
internal object TokenRevoker {
    suspend fun revoke(
        session: SteamSession,
        registry: TokenRegistry,
    ) {
        SteamDiagnostics.note("revoke: token jti is ${TokenClaims.jtiShape(session.refreshToken)}")
        val id =
            TokenClaims.tokenId(session.refreshToken)
                ?: throw SteamUnavailableException("This sign-in carries no id that Tether can match on Steam")
        require(session.steamId != 0L) { "The account's Steam id is unknown" }
        val listed = registry.list()
        val matches = listed.filter { it.tokenId == id }
        SteamDiagnostics.note(
            "revoke: Steam lists ${listed.size} sign-in(s), ${listed.count { it.loggedIn }} connected, " +
                "${matches.size} match the token's id",
        )
        if (matches.size != 1) {
            throw SteamUnavailableException(
                "Tether's sign-in was not found exactly once in the account's list (found ${matches.size})",
            )
        }
        registry.revoke(id, session.steamId)
    }
}
