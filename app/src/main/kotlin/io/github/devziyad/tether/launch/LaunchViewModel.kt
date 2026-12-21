// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.launch

import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.devziyad.tether.core.sync.SyncOutcome
import io.github.devziyad.tether.core.sync.SyncTrigger
import io.github.devziyad.tether.core.sync.Syncer
import io.github.devziyad.tether.core.sync.UnitResult
import io.github.devziyad.tether.sync.PlayRequests
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

enum class ProblemKind { CONFLICT, FAILED, WAITING }

sealed interface LaunchUi {
    data object Planning : LaunchUi

    data class Syncing(
        val title: String,
    ) : LaunchUi

    /** The request was not allowed; nothing is started. */
    data class Refused(
        val reason: String,
    ) : LaunchUi

    /** The sync did not finish cleanly; the user decides whether to start the game anyway. */
    data class Problem(
        val title: String,
        val kind: ProblemKind,
        val message: String,
    ) : LaunchUi

    /** Everything is done; the activity starts [intent] and closes. */
    data class Go(
        val intent: Intent,
    ) : LaunchUi
}

/**
 * Sync, then start the game (SPEC section 2, task 2.12). If the pull fails, conflicts or is not finished on the server,
 * the game is NOT started until the user chooses.
 */
@HiltViewModel
class LaunchViewModel
    @Inject
    constructor(
        private val planner: LaunchPlanner,
        private val coordinator: Syncer,
        private val playRequests: PlayRequests,
    ) : ViewModel() {
        private val _ui = MutableStateFlow<LaunchUi>(LaunchUi.Planning)
        val ui: StateFlow<LaunchUi> = _ui.asStateFlow()

        private var plan: LaunchPlan? = null
        private var job: Job? = null

        private var arriving: Job? = null

        /** Called with the request the screen was opened with. Ignored if there is one already (rotation). */
        fun start(request: Intent) {
            if (arriving != null) return
            replace(request)
        }

        /**
         * The latest request wins. If it is for what is already being synced (a double tap, or another file for the
         * same runner), that sync goes on and only what is started afterwards changes.
         */
        fun replace(request: Intent) {
            arriving?.cancel()
            arriving =
                viewModelScope.launch {
                    val result = planner.plan(request)
                    val next = (result as? PlanResult.Ready)?.plan
                    val current = plan
                    val sameSync =
                        job?.isActive == true &&
                            current != null &&
                            next != null &&
                            current.runnerId == next.runnerId &&
                            current.gameId == next.gameId
                    plan = next
                    if (sameSync) return@launch
                    job?.cancel()
                    if (result is PlanResult.Refused) _ui.value = LaunchUi.Refused(result.reason)
                    if (next != null) job = viewModelScope.launch { runSync(next) }
                }
        }

        /** Android did not start the game: say why instead of closing without a word. */
        fun startFailed(reason: String) {
            _ui.value = LaunchUi.Refused(reason)
        }

        fun retry() {
            val current = plan ?: return
            if (job?.isActive == true) return
            job = viewModelScope.launch { runSync(current) }
        }

        /** The user chose to start the game without a clean sync. */
        fun launchAnyway() {
            plan?.let { _ui.value = go(it) }
        }

        // Remember which game this Play press is for: presence reports that game (and no other) once the runner opens.
        private fun go(plan: LaunchPlan): LaunchUi.Go {
            plan.gameId?.let { playRequests.record(plan.runnerId, it) }
            return LaunchUi.Go(plan.intent)
        }

        private suspend fun runSync(plan: LaunchPlan) {
            _ui.value = LaunchUi.Syncing(plan.title)
            val results =
                withTimeoutOrNull(SYNC_TIMEOUT_MILLIS) {
                    if (plan.gameId != null) {
                        coordinator.syncGameId(plan.gameId, SyncTrigger.BEFORE_LAUNCH)
                    } else {
                        coordinator.syncRunner(plan.runnerId, SyncTrigger.BEFORE_LAUNCH)
                    }
                }
            currentCoroutineContext().ensureActive() // replaced in the meantime: the newer request owns the screen
            _ui.value = problemOf(plan, results) ?: go(this.plan ?: plan)
        }

        private fun problemOf(
            plan: LaunchPlan,
            results: List<UnitResult>?,
        ): LaunchUi.Problem? {
            val title = plan.title
            val failed = results?.filterIsInstance<UnitResult.Failed>().orEmpty()
            val outcomes = results?.filterIsInstance<UnitResult.Done>()?.map { it.outcome }.orEmpty()
            return when {
                results == null ->
                    LaunchUi.Problem(title, ProblemKind.FAILED, "The server did not answer in time.")
                outcomes.any { it is SyncOutcome.NeedsResolution } ->
                    LaunchUi.Problem(
                        title,
                        ProblemKind.CONFLICT,
                        "This device and another one saved different progress. Starting now would continue " +
                            "from this device's save, and nothing is overwritten. Resolve it in Tether first, " +
                            "or start anyway.",
                    )
                failed.isNotEmpty() -> LaunchUi.Problem(title, ProblemKind.FAILED, failed.first().message)
                outcomes.any { it is SyncOutcome.Waiting } ->
                    LaunchUi.Problem(
                        title,
                        ProblemKind.WAITING,
                        "Another device is still uploading a newer save. Try again in a moment, or start anyway " +
                            "with the save on this device.",
                    )
                else -> null
            }
        }

        private companion object {
            const val SYNC_TIMEOUT_MILLIS = 20_000L
        }
    }
