// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.model

import kotlin.test.Test
import kotlin.test.assertEquals

class SnapshotManifestTest {
    private val manifest =
        SnapshotManifest(
            snapshotId = "snap-1",
            gameId = "example-game",
            format = "example-format",
            device = "device-a",
            createdAt = 1_700_000_000_000,
            runner = "example.runner",
            reason = SnapshotReason.MANUAL,
            setHash = "00".repeat(32),
            files =
                listOf(
                    ManifestFile("a.bin", "11".repeat(32), 10, 5),
                    ManifestFile("dir/ü ni.bin", "22".repeat(32), 20, 6),
                ),
        )

    @Test
    fun jsonRoundTrip() {
        assertEquals(manifest, SnapshotManifest.fromJson(manifest.toJson()))
    }

    @Test
    fun totalBytesSumsFiles() {
        assertEquals(30, manifest.totalBytes)
    }

    @Test
    fun optionalFieldsDefaultToNull() {
        val json =
            """{"snapshotId":"s","gameId":"g","format":"f","device":"d","createdAt":1,
               "reason":"PRE_RESTORE","setHash":"h","files":[]}"""
        val m = SnapshotManifest.fromJson(json)
        assertEquals(null, m.runner)
        assertEquals(null, m.sessionId)
        assertEquals(SnapshotReason.PRE_RESTORE, m.reason)
    }
}
