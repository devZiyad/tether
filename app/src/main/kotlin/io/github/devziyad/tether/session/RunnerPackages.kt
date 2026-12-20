// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.session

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
 * Which runners have a play session in progress *right now*, asked of UsageStats directly. Used before a sync when
 * the detection service may not be running, so a pull can never land while a game is open (grace period included).
 */
class ForegroundProbe(
    private val registry: RegistryManager,
    private val sourceFor: (Set<String>) -> UsageSource,
    private val clock: () -> Long = System::currentTimeMillis,
) {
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
    }
}
