// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.backend.steam

import `in`.dragonbra.javasteam.steam.handlers.steamapps.PICSRequest
import `in`.dragonbra.javasteam.steam.handlers.steamapps.callback.LicenseListCallback
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout

/**
 * What the account's licenses say, read from Steam: the license list (with the `Borrowed` flag and the owner) and,
 * for each license package, the apps it grants (PICS package info, key `appids`). Both were exercised by the read-only
 * session of ADR 0007 (V8).
 */
internal object JavaSteamLibrary {
    suspend fun read(
        saved: SteamSession,
        renewer: SessionRenewer? = null,
    ): SteamOwnership {
        val link = SteamLink()
        try {
            val licenses = CompletableDeferred<LicenseListCallback>()
            link.listen<LicenseListCallback> { licenses.complete(it) }
            link.connect()
            val session = link.logOn(saved, renewer)
            val list = withTimeout(LICENSE_TIMEOUT_MS) { licenses.await() }.licenseList
            val appsByPackage = appsOf(link, list.map { it.packageID })
            return SteamOwnership(
                ownAccountId = session.steamId and ACCOUNT_ID_MASK,
                licenses =
                    list.map {
                        SteamLicense(
                            it.packageID,
                            it.licenseFlags.sumOf { flag -> flag.code() },
                            it.ownerAccountID.toLong() and ACCOUNT_ID_MASK,
                        )
                    },
                appsByPackage = appsByPackage,
            )
        } finally {
            link.finish()
        }
    }

    private suspend fun appsOf(
        link: SteamLink,
        packages: List<Int>,
    ): Map<Int, Set<Long>> {
        val tokens =
            link.apps
                .picsGetAccessTokens(emptyList(), packages)
                .await()
                .packageTokens
        val requests = packages.map { PICSRequest(it, tokens[it] ?: 0L) }
        val result = HashMap<Int, Set<Long>>()
        for (batch in requests.chunked(PACKAGES_PER_REQUEST)) {
            for (callback in link.apps
                .picsGetProductInfo(emptyList(), batch)
                .await()
                .results) {
                for ((id, info) in callback.packages) {
                    result[id] =
                        info.keyValues["appids"]
                            .children
                            .mapNotNull { it.value?.toLongOrNull() }
                            .toSet()
                }
            }
        }
        return result
    }

    private const val ACCOUNT_ID_MASK = 0xFFFFFFFFL
    private const val LICENSE_TIMEOUT_MS = 30_000L
    private const val PACKAGES_PER_REQUEST = 200
}
