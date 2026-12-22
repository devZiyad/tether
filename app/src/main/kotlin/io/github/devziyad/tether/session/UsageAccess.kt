// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.session

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Process
import android.provider.Settings
import io.github.devziyad.tether.core.session.UsageEvent
import io.github.devziyad.tether.core.session.UsageSource

/** The "usage access" special permission: granted by the user in system settings, never by a dialog. */
object UsageAccess {
    fun isGranted(context: Context): Boolean {
        val ops = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val mode = ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        return mode == AppOpsManager.MODE_ALLOWED
    }

    /** Opens the usage-access screen, scrolled to Tether where the system supports it. */
    fun settingsIntent(context: Context): Intent =
        Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)
            .setData(Uri.parse("package:${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}

/**
 * Foreground changes from UsageStatsManager. Only events of the packages in [watched] are kept, so nothing about any
 * other app leaves this class. Throws [SecurityException] if usage access was revoked.
 */
class UsageStatsSource(
    private val context: Context,
    private val watched: Set<String>,
) : UsageSource {
    override suspend fun events(
        from: Long,
        to: Long,
    ): List<UsageEvent> {
        // Android answers "no events" without usage access, which would look like "no game was opened".
        if (!UsageAccess.isGranted(context)) throw SecurityException("Usage access is not granted")
        val manager = context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
        val events = manager.queryEvents(from, to)
        val out = ArrayList<UsageEvent>()
        val event = UsageEvents.Event()
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            val pkg = event.packageName
            if (pkg in watched) {
                when (event.eventType) {
                    UsageEvents.Event.ACTIVITY_RESUMED -> out += UsageEvent(pkg, true, event.timeStamp)
                    UsageEvents.Event.ACTIVITY_PAUSED -> out += UsageEvent(pkg, false, event.timeStamp)
                }
            }
        }
        return out
    }
}
