// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.backend.steam

/**
 * Everything the app needs from a signed-in Steam connection. [JavaSteamServices] implements it;
 * [UnavailableSteamServices] says "not available" everywhere, for tests and builds without a Steam connection.
 */
public interface SteamServices {
    /** Login and sign-out. */
    public val auth: SteamAuthPort

    /** The cloud of the signed-in account, or null if nobody is signed in or Steam cannot be reached. */
    public suspend fun cloud(): SteamCloudPort?

    /** What the signed-in account's licenses say about each app, or null if unknown right now. */
    public suspend fun ownership(): SteamOwnership?

    /**
     * A fresh presence connection for one play session, or null if nobody is signed in or Steam cannot be reached.
     * The caller ends it with [SteamPresencePort.disconnect].
     */
    public suspend fun presence(): SteamPresencePort?
}

/** Used while no Steam connection is built in: login fails with [SteamAuthFailure.UNAVAILABLE], nothing syncs. */
public object UnavailableSteamServices : SteamServices {
    override val auth: SteamAuthPort =
        object : SteamAuthPort {
            override suspend fun signInWithQr(onChallenge: (String) -> Unit): SteamSession = unavailable()

            override suspend fun signInWithPassword(
                accountName: String,
                password: String,
                guard: suspend (GuardRequest) -> String?,
            ): SteamSession = unavailable()

            override suspend fun revoke(session: SteamSession) = Unit

            private fun unavailable(): Nothing = throw SteamAuthException(SteamAuthFailure.UNAVAILABLE)
        }

    override suspend fun cloud(): SteamCloudPort? = null

    override suspend fun ownership(): SteamOwnership? = null

    override suspend fun presence(): SteamPresencePort? = null
}
