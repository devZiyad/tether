// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.session

/**
 * May a game app still be open, so that its save must not be replaced (ADR 0008)?
 *
 * Android tells when an app came to the front and left it, but not when it was closed: an app that was left hours ago
 * can still be paused in memory and write its old progress later. So "closed" is only certain if the app was never
 * opened since the device started, or if the user said so and the app was not opened after that.
 */
public object OpenCheck {
    /** Events this long before the computed boot time still count: that time moves a little with the clock. */
    public const val BOOT_MARGIN_MILLIS: Long = 5 * 60_000

    /**
     * @param events what the app did since [coveredFrom], or null if Tether cannot see it (no usage access, or an app
     * it does not know).
     * @param bootedAt when the device started.
     * @param closedAt when the user said that the game is closed, or null.
     */
    public fun mayBeOpen(
        events: List<UsageEvent>?,
        coveredFrom: Long,
        bootedAt: Long,
        closedAt: Long?,
    ): Boolean {
        val sinceBoot = bootedAt - BOOT_MARGIN_MILLIS
        return when {
            closedAt != null -> events.orEmpty().any { it.foreground && it.time > closedAt }
            events == null || coveredFrom > sinceBoot -> true
            else -> events.any { it.time >= sinceBoot }
        }
    }
}
