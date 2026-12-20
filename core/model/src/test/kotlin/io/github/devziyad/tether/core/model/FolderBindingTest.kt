// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.model

import kotlin.test.Test
import kotlin.test.assertEquals

class FolderBindingTest {
    @Test
    fun roundTrips() {
        listOf(FolderBinding.Roms, FolderBinding.Other, FolderBinding.Runner("some-runner")).forEach {
            assertEquals(it, FolderBinding.decode(it.encode()))
        }
    }

    @Test
    fun unknownOrEmptyTextBecomesOther() {
        assertEquals(FolderBinding.Other, FolderBinding.decode("garbage"))
        assertEquals(FolderBinding.Other, FolderBinding.decode("runner:"))
    }
}
