// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// All values below are synthetic test data, not real hashes or title IDs.
class IdentityTest {
    @Test
    fun sha1IsLowerCased() {
        val id = Identity.of(IdentityType.ROM_SHA1, "ABCDEFABCDEFABCDEFABCDEFABCDEFABCDEFABCD")
        assertEquals("abcdefabcdefabcdefabcdefabcdefabcdefabcd", id.value)
    }

    @Test
    fun titleIdIsLowerCasedAndTrimmed() {
        val id = Identity.of(IdentityType.SWITCH_TITLE_ID, " 0100ABCDEF000000 ")
        assertEquals("0100abcdef000000", id.value)
    }

    @Test
    fun malformedValuesAreRejected() {
        assertFailsWith<IllegalArgumentException> { Identity.of(IdentityType.ROM_SHA1, "abc") }
        assertFailsWith<IllegalArgumentException> { Identity.of(IdentityType.SWITCH_TITLE_ID, "0100") }
        assertFailsWith<IllegalArgumentException> { Identity.of(IdentityType.STEAM_APP_ID, "0") }
        assertFailsWith<IllegalArgumentException> { Identity.of(IdentityType.STEAM_APP_ID, "abc") }
        assertFailsWith<IllegalArgumentException> { Identity.of(IdentityType.PACKAGE_NAME, " ") }
    }

    @Test
    fun titleIdDetection() {
        assertTrue(Identity.isSwitchTitleId("0123456789abcdef"))
        assertFalse(Identity.isSwitchTitleId("0123456789abcde"))
        assertFalse(Identity.isSwitchTitleId("0123456789abcdeg"))
    }
}
