// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.backend.steam

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// Synthetic ids. The flag combinations are the ones seen in the read-only session (ADR 0007, V8):
// [None, RegionRestrictionExpired], [Borrowed, None, RegionRestrictionExpired] and [Borrowed, None].
class SteamOwnershipTest {
    private val me = 1_000L
    private val lender = 2_000L
    private val game = 111L
    private val other = 222L

    private val regionLapsed = 0x200

    private fun ownership(
        licenses: List<SteamLicense>,
        apps: Map<Int, Set<Long>> = mapOf(1 to setOf(game), 2 to setOf(other)),
    ) = SteamOwnership(me, licenses, apps)

    @Test
    fun `an own license owns the game`() {
        val o = ownership(listOf(SteamLicense(1, 0, me)))
        assertEquals(SteamAccess.OWNED, o.accessTo(game))
        assertTrue(o.presenceAllowed(game))
    }

    @Test
    fun `a borrowed license is borrowed and presence stays off`() {
        val o = ownership(listOf(SteamLicense(1, LicenseFlags.BORROWED, lender)))
        assertEquals(SteamAccess.BORROWED, o.accessTo(game))
        assertFalse(o.presenceAllowed(game))
    }

    @Test
    fun `a license of another account counts as borrowed even without the flag`() {
        assertEquals(SteamAccess.BORROWED, ownership(listOf(SteamLicense(1, 0, lender))).accessTo(game))
    }

    @Test
    fun `owning beats borrowing in either order`() {
        val own = SteamLicense(1, 0, me)
        val borrowed = SteamLicense(1, LicenseFlags.BORROWED, lender)
        assertEquals(SteamAccess.OWNED, ownership(listOf(own, borrowed)).accessTo(game))
        assertEquals(SteamAccess.OWNED, ownership(listOf(borrowed, own)).accessTo(game))
    }

    @Test
    fun `a game without a license is not owned`() {
        val o = ownership(listOf(SteamLicense(1, 0, me)))
        assertEquals(SteamAccess.NOT_OWNED, o.accessTo(other))
        assertEquals(SteamAccess.NOT_OWNED, o.accessTo(999L))
        assertFalse(o.presenceAllowed(other))
    }

    @Test
    fun `expired and cancelled licenses grant nothing`() {
        val bits =
            listOf(
                LicenseFlags.EXPIRED,
                LicenseFlags.CANCELLED_BY_USER,
                LicenseFlags.CANCELLED_BY_ADMIN,
                LicenseFlags.CANCELLED_BY_FRIENDLY_FRAUD_LOCK,
                LicenseFlags.NOT_ACTIVATED,
                LicenseFlags.PENDING_REFUND,
                LicenseFlags.CANCELLED_BY_PARTNER,
            )
        for (bit in bits) {
            assertEquals(SteamAccess.NOT_OWNED, ownership(listOf(SteamLicense(1, bit, me))).accessTo(game), "bit $bit")
        }
    }

    @Test
    fun `an expired own license does not hide a live borrowed one`() {
        val o =
            ownership(listOf(SteamLicense(1, LicenseFlags.EXPIRED, me), SteamLicense(1, LicenseFlags.BORROWED, lender)))
        assertEquals(SteamAccess.BORROWED, o.accessTo(game))
    }

    @Test
    fun `a lapsed region restriction does not take a license away`() {
        assertEquals(SteamAccess.OWNED, ownership(listOf(SteamLicense(1, regionLapsed, me))).accessTo(game))
        val borrowed = SteamLicense(1, LicenseFlags.BORROWED or regionLapsed, lender)
        assertEquals(SteamAccess.BORROWED, ownership(listOf(borrowed)).accessTo(game))
    }

    @Test
    fun `one package can grant several apps and a package without app data grants none`() {
        val o =
            SteamOwnership(
                me,
                listOf(SteamLicense(5, 0, me), SteamLicense(6, 0, me)),
                mapOf(5 to setOf(game, other)),
            )
        assertEquals(SteamAccess.OWNED, o.accessTo(game))
        assertEquals(SteamAccess.OWNED, o.accessTo(other))
        assertEquals(SteamAccess.NOT_OWNED, o.accessTo(333L))
    }
}
