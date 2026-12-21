// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.backend.steam

import `in`.dragonbra.javasteam.enums.EResult
import `in`.dragonbra.javasteam.protobufs.steamclient.SteammessagesAuthSteamclient.CAuthentication_RefreshToken_Enumerate_Request
import `in`.dragonbra.javasteam.protobufs.steamclient.SteammessagesAuthSteamclient.CAuthentication_RefreshToken_Revoke_Request
import `in`.dragonbra.javasteam.protobufs.steamclient.SteammessagesAuthSteamclient.EAuthTokenRevokeAction
import `in`.dragonbra.javasteam.rpc.service.Authentication

/**
 * The raw Steam messages behind [TokenRevoker]: `Authentication.EnumerateTokens` and
 * `Authentication.RevokeRefreshToken` (JavaSteam's generated service, protobuf requests built here).
 *
 * **Never sent to Steam** (V7): [TokenRevoker] cannot match the token, so it never gets this far. Written from
 * JavaSteam's API. The revoke action (`Logout`) and the empty
 * `signature` are guesses until the first real test on the alt account; Steam may refuse them, and then sign-out says
 * the device must be removed by hand.
 */
internal class SteamTokenRegistry(
    private val service: Authentication,
) : TokenRegistry {
    override suspend fun list(): List<RegisteredToken> {
        val request = CAuthentication_RefreshToken_Enumerate_Request.newBuilder().setIncludeRevoked(false).build()
        val response = service.enumerateTokens(request).toFuture().awaitFuture()
        SteamDiagnostics.note("revoke: EnumerateTokens answered ${response.result}")
        if (response.result !=
            EResult.OK
        ) {
            throw SteamUnavailableException("Steam refused the sign-in list: ${response.result}")
        }
        return response.body.refreshTokensList.map { RegisteredToken(it.tokenId, it.loggedIn) }
    }

    override suspend fun revoke(
        tokenId: Long,
        steamId: Long,
    ) {
        val request =
            CAuthentication_RefreshToken_Revoke_Request
                .newBuilder()
                .setTokenId(tokenId)
                .setSteamid(steamId)
                .setRevokeAction(EAuthTokenRevokeAction.k_EAuthTokenRevokeLogout)
                .build()
        val response = service.revokeRefreshToken(request).toFuture().awaitFuture()
        SteamDiagnostics.note("revoke: RevokeRefreshToken answered ${response.result}")
        if (response.result !=
            EResult.OK
        ) {
            throw SteamUnavailableException("Steam refused to revoke the sign-in: ${response.result}")
        }
    }
}
