// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.backend.steam

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * [SteamServices] over JavaSteam. Everything that needs a signed-in account reads the saved session from [vault] and
 * returns null when nobody is signed in. Nothing here keeps a connection: each operation connects, works and logs off
 * (ADR 0007, decision 5).
 *
 * Built from JavaSteam's API and the read-only session of ADR 0007. Sign-in by QR, the license list and the cloud
 * listing were exercised there; the rest is marked unverified in the classes that implement it, and uploading is
 * refused until it has been checked against a real account.
 */
public class JavaSteamServices(
    private val vault: SteamTokenVault,
    pauses: SteamPauseStore,
    private val now: () -> Long = System::currentTimeMillis,
    private val readLicenses: (suspend (SteamSession) -> SteamOwnership)? = null,
) : SteamServices {
    /** Renews a saved sign-in that Steam refuses (once, never in a loop) and saves the new token (ADR 0007, V6). */
    private val renewer = SessionRenewer(vault, now)

    /** Shared by the cloud, the license list and presence: a refusal in one of them pauses all three. */
    private val backoff = SteamBackoff(pauses, now)

    override val auth: SteamAuthPort = JavaSteamAuth()

    private class Cached(
        val steamId: Long,
        val at: Long,
        val ownership: SteamOwnership,
    )

    private val ownershipLock = Mutex()
    private var cached: Cached? = null

    override suspend fun cloud(): SteamCloudPort? = vault.load()?.let { JavaSteamCloud(it, renewer, backoff) }

    /**
     * What the licenses say. Reading them is a whole Steam logon, and screens ask often, so the answer is kept for
     * [OWNERSHIP_TTL_MS]: opening several game pages in a row costs one logon, not one each (ADR 0007: rare logons).
     */
    override suspend fun ownership(): SteamOwnership? {
        val session = vault.load() ?: return null
        return ownershipLock.withLock {
            val hit = cached?.takeIf { it.steamId == session.steamId && now() - it.at < OWNERSHIP_TTL_MS }
            hit?.ownership
                ?: backoff
                    .guard { readLicenses?.invoke(session) ?: JavaSteamLibrary.read(session, renewer) }
                    .also { cached = Cached(session.steamId, now(), it) }
        }
    }

    override suspend fun presence(): SteamPresencePort? = vault.load()?.let { JavaSteamPresence(it, renewer, backoff) }

    private companion object {
        const val OWNERSHIP_TTL_MS = 10 * 60_000L
    }
}
