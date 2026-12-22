// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.sync

import io.github.devziyad.tether.core.registry.FetchResult
import io.github.devziyad.tether.core.registry.RegistryRepository
import io.github.devziyad.tether.core.session.UsageEvent
import io.github.devziyad.tether.core.session.UsageSource
import io.github.devziyad.tether.data.RegistryManager
import io.github.devziyad.tether.session.ForegroundProbe
import java.io.File

/**
 * The real [SaveGuard] and [ForegroundProbe] over made-up usage events: the app of [RUNNER] was not opened since the
 * device started an hour ago, unless [opened] is called. Any other runner is one Tether knows no app for.
 */
class FakeGuard(
    dir: File,
) {
    private val events = ArrayList<UsageEvent>()

    /** False: usage access is not granted. */
    var usageAccess = true

    private val source =
        object : UsageSource {
            override suspend fun events(
                from: Long,
                to: Long,
            ): List<UsageEvent> =
                if (usageAccess) events.filter { it.time in from..to } else throw SecurityException("no usage access")
        }

    private val registry =
        RegistryManager(
            RegistryRepository(
                File(dir, "guard-registry").toPath(),
                { REGISTRY.byteInputStream() },
                { _, _, _ -> FetchResult.Failed("offline") },
            ),
        )

    val probe =
        ForegroundProbe(registry, { source }, bootedAt = { System.currentTimeMillis() - HOUR_MILLIS })
    val guard = SaveGuard(ActiveRunners(), probe)

    /** The runner's app was opened just now and left again: it may be paused. */
    fun opened() {
        Thread.sleep(2) // strictly later than whatever happened before
        val now = System.currentTimeMillis()
        events += UsageEvent(PACKAGE, foreground = true, time = now)
        events += UsageEvent(PACKAGE, foreground = false, time = now)
        Thread.sleep(2)
    }

    companion object {
        const val RUNNER = "synthetic-runner"
        private const val PACKAGE = "example.synthetic.app"
        private const val HOUR_MILLIS = 3_600_000L
        private const val REGISTRY =
            """{"schemaVersion":1,"version":"t","runners":[{"runnerId":"$RUNNER","name":"Synthetic runner",
            "packages":["$PACKAGE"],"unit":{"key":"{id|lower}","name":"Title {id|lower}",
            "identity":[{"type":"switchTitleId","value":"{id}"}]},
            "rules":[{"match":"^(?<id>[0-9a-f]{16})/","as":"save","include":"{id}/**"}]}],"games":[]}"""
    }
}
