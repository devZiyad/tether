// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.session

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.devziyad.tether.data.AppSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Restarts session detection after a reboot, but only if the user turned it on and usage access is still granted.
 * `specialUse` services may be started from here on Android 15 (the restriction covers other types, such as dataSync).
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val app = context.applicationContext
        val pending = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                if (AppSettings(app).sessionDetection.first() && UsageAccess.isGranted(app)) SessionService.start(app)
            } finally {
                pending.finish()
            }
        }
    }
}
