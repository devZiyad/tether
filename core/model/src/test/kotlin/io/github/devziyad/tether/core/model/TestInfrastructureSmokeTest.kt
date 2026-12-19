// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.model

import kotlin.test.Test
import kotlin.test.assertEquals

/** Verifies the unit-test toolchain (kotlin-test on the JUnit platform) is wired up. Not a domain test. */
class TestInfrastructureSmokeTest {
    @Test
    fun testRunnerExecutes() {
        assertEquals(4, 2 + 2)
    }
}
