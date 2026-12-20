// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.core.session

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// Invented packages and a scripted fake source; virtual time.
@OptIn(ExperimentalCoroutinesApi::class)
class SessionMonitorTest {
    private val alpha = "com.example.alpha"

    private class FakeSource(
        val time: () -> Long,
    ) : UsageSource {
        val all = ArrayList<UsageEvent>()
        var calls = 0
        var failWith: Exception? = null

        override suspend fun events(
            from: Long,
            to: Long,
        ): List<UsageEvent> {
            calls++
            failWith?.let { throw it }
            return all.filter { it.time in from..to }
        }
    }

    private class FakeLog(
        var open: Pair<Long, ActiveSession>? = null,
    ) : SessionLog {
        val started = ArrayList<ActiveSession>()
        val ended = ArrayList<Pair<Long, Long>>()

        override suspend fun openSession() = open

        override suspend fun started(session: ActiveSession): Long = (started.size + 1L).also { started += session }

        override suspend fun ended(
            rowId: Long,
            endedAt: Long,
        ) {
            ended += rowId to endedAt
        }
    }

    private class Recorder(
        val failStart: Boolean = false,
    ) : SessionListener {
        val calls = ArrayList<String>()

        override suspend fun onStarted(session: ActiveSession) {
            calls += "start ${session.runnerId}"
            if (failStart) error("listener broke")
        }

        override suspend fun onResumed(session: ActiveSession) {
            calls += "resume ${session.runnerId}"
        }

        override suspend fun onEnded(
            session: ActiveSession,
            endedAt: Long,
            rowId: Long,
        ) {
            calls += "end ${session.runnerId} $endedAt row$rowId"
        }
    }

    private fun TestScope.monitor(
        source: FakeSource,
        log: FakeLog = FakeLog(),
        listener: SessionListener = Recorder(),
        errors: MutableList<Throwable> = ArrayList(),
    ) = SessionMonitor(source, log, listener, mapOf(alpha to "alpha"), { currentTime }, onError = { errors += it })

    @Test
    fun aSessionIsLoggedAndReportedWhenItStartsAndEnds() =
        runTest {
            val source = FakeSource { currentTime }
            val log = FakeLog()
            val listener = Recorder()
            val screen = MutableStateFlow(true)
            val job = launch { monitor(source, log, listener).run(screen) }
            runCurrent()
            source.all += UsageEvent(alpha, true, 1_000)
            advanceTimeBy(10_000)
            assertEquals(listOf("start alpha"), listener.calls)
            source.all += UsageEvent(alpha, false, 60_000)
            advanceTimeBy(120_000)
            assertEquals(listOf("start alpha", "end alpha 60000 row1"), listener.calls)
            assertEquals(listOf(1L to 60_000L), log.ended)
            job.cancel()
        }

    @Test
    fun aRunnerThatOpensAfterALongIdleStretchIsNoticedWithinFiveSeconds() =
        runTest {
            val source = FakeSource { currentTime }
            val listener = Recorder()
            val screen = MutableStateFlow(true)
            val job = launch { monitor(source, listener = listener).run(screen) }
            runCurrent()
            advanceTimeBy(600_000)
            source.all += UsageEvent(alpha, true, currentTime + 1)
            advanceTimeBy(5_100)
            assertEquals(listOf("start alpha"), listener.calls)
            job.cancel()
        }

    @Test
    fun aSessionThatWasOpenWhenDetectionRestartedIsReportedAsResumedNotAsANewStart() =
        runTest {
            val source = FakeSource { currentTime }
            val listener = Recorder()
            val open = ActiveSession("alpha", alpha, 500)
            val screen = MutableStateFlow(true)
            val job = launch { monitor(source, FakeLog(open = 7L to open), listener).run(screen) }
            runCurrent()
            assertEquals(listOf("resume alpha"), listener.calls)
            job.cancel()
        }

    @Test
    fun nothingIsPolledWhileTheScreenIsOffAndMissedEventsAreCaughtUpOnWake() =
        runTest {
            val source = FakeSource { currentTime }
            val listener = Recorder()
            val screen = MutableStateFlow(true)
            val job = launch { monitor(source, listener = listener).run(screen) }
            runCurrent()
            screen.value = false
            runCurrent()
            val callsAtOff = source.calls
            // The game was played and closed entirely while the screen was off.
            source.all += listOf(UsageEvent(alpha, true, 20_000), UsageEvent(alpha, false, 50_000))
            advanceTimeBy(600_000)
            assertEquals(callsAtOff, source.calls, "no polling with the screen off")
            screen.value = true
            advanceTimeBy(1_000)
            assertEquals(listOf("start alpha", "end alpha 50000 row1"), listener.calls)
            job.cancel()
        }

    @Test
    fun pollingBacksOffWhenNothingIsRunningAndSpeedsUpWhenARunnerAppears() =
        runTest {
            val source = FakeSource { currentTime }
            val screen = MutableStateFlow(true)
            val job = launch { monitor(source).run(screen) }
            runCurrent()
            advanceTimeBy(300_000)
            val idleCalls = source.calls
            assertTrue(idleCalls < 90, "idle polling stays cheap: $idleCalls calls in 5 minutes")
            source.all += UsageEvent(alpha, true, currentTime + 1)
            advanceTimeBy(40_000)
            val before = source.calls
            advanceTimeBy(60_000)
            assertTrue(source.calls - before >= 10, "active polling is every 5 s")
            job.cancel()
        }

    @Test
    fun aSessionOpenWhenTheProcessDiedEndsAtTheTimeTheAppReallyLeft() =
        runTest {
            val source = FakeSource { currentTime }
            val session = ActiveSession("alpha", alpha, 1_000)
            val log = FakeLog(open = 7L to session)
            val listener = Recorder()
            advanceTimeBy(500_000)
            source.all += UsageEvent(alpha, false, 90_000)
            val job = launch { monitor(source, log, listener).run(MutableStateFlow(true)) }
            advanceTimeBy(1_000)
            assertEquals(listOf("resume alpha", "end alpha 90000 row7"), listener.calls)
            assertEquals(listOf(7L to 90_000L), log.ended)
            job.cancel()
        }

    @Test
    fun history_beforeTheMonitorStartedIsNotReplayedAsASession() =
        runTest {
            val source = FakeSource { currentTime }
            val listener = Recorder()
            advanceTimeBy(100_000)
            source.all += UsageEvent(alpha, true, 5_000)
            val job = launch { monitor(source, listener = listener).run(MutableStateFlow(true)) }
            advanceTimeBy(60_000)
            assertEquals(emptyList(), listener.calls)
            job.cancel()
        }

    @Test
    fun aFailingListenerIsReportedAndDetectionKeepsGoing() =
        runTest {
            val source = FakeSource { currentTime }
            val listener = Recorder(failStart = true)
            val errors = ArrayList<Throwable>()
            val job = launch { monitor(source, listener = listener, errors = errors).run(MutableStateFlow(true)) }
            runCurrent()
            source.all += listOf(UsageEvent(alpha, true, 1_000), UsageEvent(alpha, false, 5_000))
            advanceTimeBy(120_000)
            assertEquals(1, errors.size)
            assertTrue("end alpha 5000 row1" in listener.calls)
            job.cancel()
        }

    @Test
    fun anEventIsNeverDeliveredTwice() =
        runTest {
            val source = FakeSource { currentTime }
            val listener = Recorder()
            val job = launch { monitor(source, listener = listener).run(MutableStateFlow(true)) }
            runCurrent()
            source.all += listOf(UsageEvent(alpha, true, 1_000), UsageEvent(alpha, false, 3_000))
            advanceTimeBy(600_000)
            assertEquals(2, listener.calls.size, listener.calls.toString())
            job.cancel()
        }
}
