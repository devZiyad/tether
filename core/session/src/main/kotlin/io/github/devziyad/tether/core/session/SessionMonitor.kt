// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.session

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * Where foreground changes come from. On Android: UsageStatsManager. May throw [SecurityException] if access is
 * revoked.
 */
public interface UsageSource {
    /** Foreground/background events with `from <= time <= to`, in any order. */
    public suspend fun events(
        from: Long,
        to: Long,
    ): List<UsageEvent>
}

/** Persistence of sessions, so one that was open when the process died can be closed correctly afterwards. */
public interface SessionLog {
    /** The session that was recorded as started but never as ended, if any. */
    public suspend fun openSession(): Pair<Long, ActiveSession>?

    /** Records a start; returns a row id for [ended]. */
    public suspend fun started(session: ActiveSession): Long

    public suspend fun ended(
        rowId: Long,
        endedAt: Long,
    )
}

/** Told about sessions as they happen. It is where "sync after the game closes" hooks in. */
public interface SessionListener {
    public suspend fun onStarted(session: ActiveSession)

    /**
     * Detection restarted (process death, update) while [session] was open: it continues, it is not a new start. It
     * is still how a listener learns the runner is open.
     */
    public suspend fun onResumed(session: ActiveSession) {}

    public suspend fun onEnded(
        session: ActiveSession,
        endedAt: Long,
        rowId: Long,
    )
}

/**
 * Watches [source] for the runners in [packages] and reports sessions to [listener].
 *
 * Polling happens only while the screen is on (the loop is cancelled when it turns off and catches up from the
 * events it missed when it turns on again), is frequent only while a runner is in the foreground, and backs off
 * otherwise ([PollPolicy]). A failing listener never stops detection; the failure goes to [onError].
 */
public class SessionMonitor(
    private val source: UsageSource,
    private val log: SessionLog,
    private val listener: SessionListener,
    packages: Map<String, String>,
    private val clock: () -> Long,
    private val policy: PollPolicy = PollPolicy(),
    private val onError: (Throwable) -> Unit = {},
) {
    private val tracker = SessionTracker(packages)
    private val rows = HashMap<ActiveSession, Long>()
    private var lastSeen = 0L
    private var started = false

    /** Runs until cancelled. [screenOn] emits the current state first, then changes. */
    @OptIn(ExperimentalCoroutinesApi::class)
    public suspend fun run(screenOn: Flow<Boolean>) {
        screenOn.distinctUntilChanged().collectLatest { on ->
            if (on) pollWhileOn()
        }
    }

    private suspend fun pollWhileOn() {
        policy.reset()
        if (!started) recover()
        while (true) {
            poll()
            delay(policy.next(tracker.runnerInForeground()))
        }
    }

    /** After a restart: continue the session that was open, and replay what happened since it began. */
    private suspend fun recover() {
        val open = log.openSession()
        if (open != null) {
            tracker.restore(open.second)
            rows[open.second] = open.first
            lastSeen = open.second.startedAt - 1
            isolated { listener.onResumed(open.second) }
        } else {
            lastSeen = clock()
        }
        started = true
    }

    private suspend fun poll() {
        val now = clock()
        val fresh = source.events(lastSeen, now).filter { it.time > lastSeen }
        fresh.maxOfOrNull { it.time }?.let { lastSeen = it }
        for (event in tracker.onEvents(fresh, now)) dispatch(event)
    }

    private suspend fun dispatch(event: SessionEvent) =
        isolated {
            when (event) {
                is SessionEvent.Started -> {
                    rows[event.session] = log.started(event.session)
                    listener.onStarted(event.session)
                }
                is SessionEvent.Ended -> {
                    val row = rows.remove(event.session) ?: log.started(event.session)
                    log.ended(row, event.endedAt)
                    listener.onEnded(event.session, event.endedAt, row)
                }
            }
        }

    private suspend fun isolated(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (
            @Suppress("TooGenericExceptionCaught") e: Exception, // a failing listener must not stop detection
        ) {
            onError(e)
        }
    }
}
