// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.backend.steam

import org.junit.jupiter.api.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// Synthetic names only. Temporary, like the gate itself.
class SteamUploadGateTest {
    private fun upload(path: String = "a.dat") = CloudUpload("%Root%Studio/Game/", path, byteArrayOf(1), -1)

    private fun batch(vararg uploads: CloudUpload) = CloudBatch(uploads.toList(), emptyList())

    @Test
    fun nothingIsAllowedUntilArmed() {
        assertFalse(SteamUploadGate.allows(1, batch(upload())))
    }

    @Test
    fun theArmedUploadIsAllowedOnceOnly() {
        SteamUploadGate.armOnce(1, "%Root%Studio/Game/", "a.dat")
        assertTrue(SteamUploadGate.allows(1, batch(upload())))
        assertFalse(SteamUploadGate.allows(1, batch(upload())))
    }

    @Test
    fun anotherFileOrAppIsRefusedAndSpendsThePermit() {
        SteamUploadGate.armOnce(1, "%Root%Studio/Game/", "a.dat")
        assertFalse(SteamUploadGate.allows(1, batch(upload("b.dat"))))
        assertFalse(SteamUploadGate.allows(1, batch(upload())))

        SteamUploadGate.armOnce(1, "%Root%Studio/Game/", "a.dat")
        assertFalse(SteamUploadGate.allows(2, batch(upload())))
    }

    @Test
    fun moreThanOneFileOrAnyRemovalIsRefused() {
        SteamUploadGate.armOnce(1, "%Root%Studio/Game/", "a.dat")
        assertFalse(SteamUploadGate.allows(1, batch(upload(), upload("b.dat"))))

        SteamUploadGate.armOnce(1, "%Root%Studio/Game/", "a.dat")
        val withRemoval = CloudBatch(listOf(upload()), listOf(CloudRemoval("%Root%Studio/Game/", "c.dat")))
        assertFalse(SteamUploadGate.allows(1, withRemoval))
    }
}
