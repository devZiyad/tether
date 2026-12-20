// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.backend.steam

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
) : SteamServices {
    override val auth: SteamAuthPort = JavaSteamAuth()

    override suspend fun cloud(): SteamCloudPort? = vault.load()?.let(::JavaSteamCloud)

    override suspend fun ownership(): SteamOwnership? = vault.load()?.let { JavaSteamLibrary.read(it) }

    override suspend fun presence(): SteamPresencePort? = vault.load()?.let(::JavaSteamPresence)
}
