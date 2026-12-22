// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.session

import android.os.SystemClock
import io.github.devziyad.tether.core.session.OpenCheck
import io.github.devziyad.tether.core.session.SessionTracker
import io.github.devziyad.tether.core.session.UsageEvent
import io.github.devziyad.tether.core.session.UsageSource
import io.github.devziyad.tether.data.RegistryManager

/** Android package name to runner id, for every runner profile in the registry that lists packages. */
suspend fun RegistryManager.runnerPackages(): Map<String, String> =
    current()
        .catalog.runners
        .flatMap { runner -> runner.profile.packages.map { it to runner.runnerId } }
        .toMap()

/** Runner id to the Android packages the registry lists for it. */
suspend fun RegistryManager.packagesByRunner(): Map<String, List<String>> =
    current().catalog.runners.associate { it.runnerId to it.profile.packages }

/**
 * Asks UsageStats directly about the runners' apps, because the detection service may not be running: which one has a
 * play session in progress *right now* (grace period included), and which may still be open somewhere.
 */
class ForegroundProbe(
    private val registry: RegistryManager,
    private val sourceFor: (Set<String>) -> UsageSource,
    private val clock: () -> Long = System::currentTimeMillis,
    private val bootedAt: () -> Long = { System.currentTimeMillis() - SystemClock.elapsedRealtime() },
) {
    /**
     * False only if [runnerId]'s app is certainly closed, or the user said so at [closedAt] and it was not opened since
     * (see [OpenCheck]). A runner without packages in the registry is one Tether cannot see.
     */
    @Suppress("SwallowedException") // no usage access means "cannot tell"
    suspend fun mayBeOpen(
        runnerId: String?,
        closedAt: Long?,
    ): Boolean {
        val packages =
            registry
                .packagesByRunner()[runnerId]
                .orEmpty()
                .toSet()
        val now = clock()
        val boot = bootedAt()
        val from = maxOf(boot - OpenCheck.BOOT_MARGIN_MILLIS, now - OPEN_LOOKBACK_MILLIS)
        val events =
            try {
                if (packages.isEmpty()) null else sourceFor(packages).events(from, now)
            } catch (e: SecurityException) {
                null
            }
        return OpenCheck.mayBeOpen(events, from, boot, closedAt)
    }

    suspend fun runningRunners(): Set<String> {
        val packages = registry.runnerPackages()
        val now = clock()
        val events = if (packages.isEmpty()) emptyList() else recentEvents(packages.keys, now)
        val tracker = SessionTracker(packages)
        tracker.onEvents(events.sortedBy { it.time }, now)
        return setOfNotNull(tracker.active()?.runnerId)
    }

    // Revoked usage access means "cannot tell"; the caller then has no evidence of a running game.
    @Suppress("SwallowedException")
    private suspend fun recentEvents(
        watched: Set<String>,
        now: Long,
    ): List<UsageEvent> =
        try {
            sourceFor(watched).events(now - LOOKBACK_MILLIS, now)
        } catch (e: SecurityException) {
            emptyList()
        }

    private companion object {
        const val LOOKBACK_MILLIS = 12L * 60 * 60 * 1000

        // Android keeps the events only "a few days". A device that has been on for longer counts as "cannot tell".
        const val OPEN_LOOKBACK_MILLIS = 3L * 24 * 60 * 60 * 1000
    }
}
