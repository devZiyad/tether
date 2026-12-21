// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.launch

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.MediaStore
import androidx.core.content.IntentCompat
import io.github.devziyad.tether.core.data.TetherDatabase
import io.github.devziyad.tether.data.RegistryManager
import io.github.devziyad.tether.session.packagesByRunner

/** What to sync and what to start. [gameId] is null when the request named a runner only. */
class LaunchPlan(
    val runnerId: String,
    val gameId: String?,
    val title: String,
    val intent: Intent,
)

sealed interface PlanResult {
    data class Ready(
        val plan: LaunchPlan,
    ) : PlanResult

    /** The request is refused; [reason] is safe to show. */
    data class Refused(
        val reason: String,
    ) : PlanResult
}

/**
 * Turns a "sync then launch" request into a plan, and decides whether it is allowed. Anything that is not a package
 * listed for a runner in the registry is refused, so Tether cannot be used to start arbitrary apps.
 */
class LaunchPlanner(
    private val context: Context,
    private val db: TetherDatabase,
    private val registry: RegistryManager,
) {
    /** The extras of a request, once they could be read. */
    private class Asked(
        val gameId: String?,
        val forwarded: Intent?,
    )

    suspend fun plan(request: Intent): PlanResult {
        val asked = read(request) ?: return PlanResult.Refused("Tether could not read the request.")
        return when {
            asked.gameId != null -> planForGame(asked.gameId)
            asked.forwarded != null -> planForIntent(asked.forwarded)
            else -> PlanResult.Refused("The request names neither a game nor an intent to launch.")
        }
    }

    // Reading an extra unpacks what another app sent, and Android throws several unrelated RuntimeExceptions when that
    // is damaged or of a class only the other app has.
    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    private fun read(request: Intent): Asked? =
        try {
            Asked(
                request.getStringExtra(SyncThenLaunch.EXTRA_GAME_ID),
                IntentCompat.getParcelableExtra(request, SyncThenLaunch.EXTRA_LAUNCH_INTENT, Intent::class.java),
            )
        } catch (e: RuntimeException) {
            null
        }

    private suspend fun planForGame(gameId: String): PlanResult {
        val game = db.gameDao().getGame(gameId) ?: return PlanResult.Refused("Tether does not know that game.")
        val byRunner = registry.packagesByRunner()
        val target =
            db.locationDao().locationsFor(gameId).firstNotNullOfOrNull { location ->
                byRunner[location.runner].orEmpty().firstNotNullOfOrNull { pkg ->
                    context.packageManager.getLaunchIntentForPackage(pkg)?.let { location.runner to it }
                }
            }
        return if (target == null) {
            PlanResult.Refused("The app that plays ${game.name} is not installed or not in the registry.")
        } else {
            PlanResult.Ready(LaunchPlan(target.first, gameId, game.name, target.second))
        }
    }

    private suspend fun planForIntent(forwarded: Intent): PlanResult {
        val pkg = forwarded.component?.packageName ?: forwarded.`package`
        val runner =
            pkg?.let { p ->
                registry
                    .packagesByRunner()
                    .entries
                    .firstOrNull { p in it.value }
                    ?.key
            }
        return when {
            pkg == null || runner == null ->
                PlanResult.Refused("Tether only starts game runners that are listed in the registry.")
            forwarded.action in FILE_PASSING_ACTIONS ->
                PlanResult.Refused("Tether does not pass on requests that share a file or ask for a photo or video.")
            !PlainExtras.only(forwarded) ->
                PlanResult.Refused("Tether does not pass on requests with another request, or unknown data, inside.")
            else -> PlanResult.Ready(LaunchPlan(runner, null, label(pkg), sanitize(forwarded, pkg)))
        }
    }

    private fun label(pkg: String): String =
        try {
            context.packageManager.getApplicationLabel(context.packageManager.getApplicationInfo(pkg, 0)).toString()
        } catch (e: PackageManager.NameNotFoundException) {
            pkg.also { e.message }
        }

    companion object {
        private const val GRANT_FLAGS =
            Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                Intent.FLAG_GRANT_PREFIX_URI_PERMISSION

        /**
         * For these actions Android itself turns extras (a stream, an output file, an intent inside) into clip data
         * and grant flags when the activity is started, after [sanitize] removed them. The grant would be made in
         * Tether's name, so they are refused whatever their extras say. Starting a game needs none of them.
         */
        private val FILE_PASSING_ACTIONS =
            setOf(
                Intent.ACTION_SEND,
                Intent.ACTION_SEND_MULTIPLE,
                Intent.ACTION_CHOOSER,
                MediaStore.ACTION_IMAGE_CAPTURE,
                MediaStore.ACTION_IMAGE_CAPTURE_SECURE,
                MediaStore.ACTION_VIDEO_CAPTURE,
                "android.provider.action.MOTION_PHOTO_CAPTURE", // constants newer than the minimum Android version
                "android.provider.action.MOTION_PHOTO_CAPTURE_SECURE",
            )

        /**
         * A copy of the frontend's intent that is safe to send on its behalf: pinned to [pkg], no selector, no URI
         * grant flags and no clip data (Tether never held those grants, and must not pass any on), and started in a
         * new task.
         */
        fun sanitize(
            original: Intent,
            pkg: String,
        ): Intent =
            Intent(original).apply {
                selector = null
                sourceBounds = null
                clipData = null
                flags = (flags and GRANT_FLAGS.inv()) or Intent.FLAG_ACTIVITY_NEW_TASK
                if (component == null) setPackage(pkg)
            }
    }
}
