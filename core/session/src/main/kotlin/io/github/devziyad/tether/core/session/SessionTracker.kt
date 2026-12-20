// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.session

/** A foreground change of one app, as reported by the platform (Android UsageStats). Times are wall-clock millis. */
public data class UsageEvent(
    val packageName: String,
    val foreground: Boolean,
    val time: Long,
)

/** A play session in progress. [runnerId] comes from the registry's runner `packages`. */
public data class ActiveSession(
    val runnerId: String,
    val packageName: String,
    val startedAt: Long,
)

public sealed interface SessionEvent {
    public data class Started(
        val session: ActiveSession,
    ) : SessionEvent

    /** [endedAt] is when the runner actually left the foreground, not when the tracker noticed. */
    public data class Ended(
        val session: ActiveSession,
        val endedAt: Long,
    ) : SessionEvent
}

/**
 * Turns foreground events into play sessions for the runners in [packages] (package name to runner id). It knows no
 * runner by name: the map comes from the registry.
 *
 * - A session starts when a watched package comes to the foreground and ends when it has been in the background for
 *   [graceMillis] without coming back, which absorbs an app's own screen changes (one activity pauses as the next
 *   resumes) and short trips to the notification shade. The end time is the time the app left the foreground.
 * - Events are applied in time order, so a late or batched query gives the same result as live polling.
 * - It holds no clock and no I/O, so a process restart can [restore] an open session and replay the events since its
 *   start to find out how it ended.
 */
public class SessionTracker(
    private val packages: Map<String, String>,
    private val graceMillis: Long = DEFAULT_GRACE_MILLIS,
) {
    private var active: ActiveSession? = null

    /** When the active session's app last went to the background, or null while it is in the foreground. */
    private var leftAt: Long? = null

    public fun active(): ActiveSession? = active

    /** True while a watched app is in the foreground (polling should then be frequent). */
    public fun runnerInForeground(): Boolean = active != null && leftAt == null

    /** Continues a session that was open when the process died. Replay the events since [session]'s start next. */
    public fun restore(session: ActiveSession) {
        active = session
        leftAt = null
    }

    /**
     * Applies [events] (any order) and then closes the session if its app has been away for the grace period as of
     * [now]. Returns what happened, in order.
     */
    public fun onEvents(
        events: List<UsageEvent>,
        now: Long,
    ): List<SessionEvent> {
        val out = ArrayList<SessionEvent>()
        for (event in events.sortedBy { it.time }) {
            val runner = packages[event.packageName] ?: continue
            closeIfStale(event.time, out) // a long absence ends the session before this event is applied
            if (event.foreground) enter(event, runner, out) else leave(event)
        }
        closeIfStale(now, out)
        return out
    }

    private fun enter(
        event: UsageEvent,
        runner: String,
        out: MutableList<SessionEvent>,
    ) {
        val current = active
        if (current != null && current.packageName == event.packageName) {
            leftAt = null // came back within the grace period (or never left): same session
            return
        }
        if (current != null) {
            out += SessionEvent.Ended(current, leftAt ?: event.time)
        }
        val session = ActiveSession(runner, event.packageName, event.time)
        active = session
        leftAt = null
        out += SessionEvent.Started(session)
    }

    private fun leave(event: UsageEvent) {
        val current = active ?: return
        if (current.packageName == event.packageName && leftAt == null) leftAt = event.time
    }

    private fun closeIfStale(
        at: Long,
        out: MutableList<SessionEvent>,
    ) {
        val current = active
        val left = leftAt
        if (current != null && left != null && at - left >= graceMillis) {
            out += SessionEvent.Ended(current, left)
            active = null
            leftAt = null
        }
    }

    public companion object {
        public const val DEFAULT_GRACE_MILLIS: Long = 20_000
    }
}

/**
 * Decides which game a play session belongs to. The platform only says which **app** was in the foreground, and one
 * runner (Peanuts Native, RetroArch) hosts many games, so the app alone cannot say which game was played. The honest
 * signal available is the save data: if exactly one game's save changed during the session, it was that game;
 * otherwise the time is recorded for the runner as "unattributed". Precise per-game attribution needs the runner to
 * tell us (the Phase 5 SDK). See ADR 0006.
 */
public object Attribution {
    public fun gameFor(changedGameIds: Set<String>): String? = changedGameIds.singleOrNull()
}

/**
 * How long to wait before the next foreground check. It is cheap by design: frequent only while a watched app is in
 * the foreground (so a session's end is noticed promptly), and backing off while nothing watched is running.
 * Polling is not done at all while the screen is off (the caller stops and replays the missed events on wake-up).
 */
public class PollPolicy(
    private val activeMillis: Long = ACTIVE_MILLIS,
    private val minIdleMillis: Long = MIN_IDLE_MILLIS,
    private val maxIdleMillis: Long = MAX_IDLE_MILLIS,
) {
    private var idle = minIdleMillis

    /** The delay before the next poll, given what the last poll saw. */
    public fun next(runnerInForeground: Boolean): Long {
        if (runnerInForeground) {
            idle = minIdleMillis
            return activeMillis
        }
        val delay = idle
        idle = minOf(idle * 2, maxIdleMillis)
        return delay
    }

    /** Forget the back-off, for example when the screen turns on. */
    public fun reset() {
        idle = minIdleMillis
    }

    public companion object {
        public const val ACTIVE_MILLIS: Long = 5_000
        public const val MIN_IDLE_MILLIS: Long = 2_000

        // A runner that opens is noticed within this long (found in acceptance: a 30 s ceiling meant ~15 s on average
        // before "newer save" could be shown). The query is a cheap local call, and only runs with the screen on.
        public const val MAX_IDLE_MILLIS: Long = 5_000
    }
}
