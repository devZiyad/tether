// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.backend.steam

/** How the signed-in Steam account can use a game (ADR 0007, section 5). */
public enum class SteamAccess {
    /** No active license grants the game. */
    NOT_OWNED,

    /** The account owns it itself. */
    OWNED,

    /** Only family sharing grants it: the copy belongs to another account. */
    BORROWED,
}

/**
 * One license of the account, as Steam lists it.
 *
 * @property flags Steam's license flag bits (`ELicenseFlags`, see [LicenseFlags]).
 * @property ownerAccountId the account the license belongs to. For a borrowed license that is the lender.
 */
public data class SteamLicense(
    val packageId: Int,
    val flags: Int,
    val ownerAccountId: Long,
)

/** The `ELicenseFlags` bits that matter here: Steam protocol constants. */
public object LicenseFlags {
    public const val PENDING: Int = 0x04
    public const val EXPIRED: Int = 0x08
    public const val CANCELLED_BY_USER: Int = 0x10
    public const val CANCELLED_BY_ADMIN: Int = 0x20
    public const val CANCELLED_BY_FRIENDLY_FRAUD_LOCK: Int = 0x400
    public const val NOT_ACTIVATED: Int = 0x800
    public const val PENDING_REFUND: Int = 0x2000
    public const val BORROWED: Int = 0x4000
    public const val CANCELLED_BY_PARTNER: Int = 0x40000

    /**
     * A license with one of these bits no longer grants its apps. `RegionRestrictionExpired` is **not** listed: in the
     * read-only session (ADR 0007, V8) it appeared on the account's own non-borrowed licenses together with `None`,
     * and it reads as "the region restriction has lapsed", which does not take the license away. That reading is
     * unverified; ownership only drives a badge and the sync and presence opt-ins, and Steam itself still decides
     * what a logon may do.
     */
    public const val INACTIVE: Int =
        EXPIRED or CANCELLED_BY_USER or CANCELLED_BY_ADMIN or CANCELLED_BY_FRIENDLY_FRAUD_LOCK or
            NOT_ACTIVATED or PENDING_REFUND or CANCELLED_BY_PARTNER
}

/**
 * What the account's licenses say about each app.
 *
 * @param ownAccountId the signed-in account id: a license owned by another account is a borrowed one even if the
 * `Borrowed` flag were missing.
 * @param appsByPackage which apps each license package grants (from Steam's package info).
 */
public class SteamOwnership(
    private val ownAccountId: Long,
    licenses: List<SteamLicense>,
    appsByPackage: Map<Int, Set<Long>>,
) {
    private val access = HashMap<Long, SteamAccess>()

    init {
        for (license in licenses.filter { it.flags and LicenseFlags.INACTIVE == 0 }) {
            val kind = if (isBorrowed(license)) SteamAccess.BORROWED else SteamAccess.OWNED
            for (app in appsByPackage[license.packageId].orEmpty()) {
                // Owning beats borrowing: an own license is never shown as a borrowed one.
                if (access[app] != SteamAccess.OWNED) access[app] = kind
            }
        }
    }

    private fun isBorrowed(license: SteamLicense) =
        license.flags and LicenseFlags.BORROWED != 0 || license.ownerAccountId != ownAccountId

    /** How the account can use [appId]. */
    public fun accessTo(appId: Long): SteamAccess = access[appId] ?: SteamAccess.NOT_OWNED

    /**
     * Whether Tether may send presence ("playing") for [appId] now. Borrowed games are excluded until their effect on
     * the lender is tested (ADR 0007, V9); not owned games never qualify.
     */
    public fun presenceAllowed(appId: Long): Boolean = accessTo(appId) == SteamAccess.OWNED
}
