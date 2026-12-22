// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether

import android.app.Application
import android.content.pm.ApplicationInfo
import android.util.Log
import dagger.Lazy
import dagger.hilt.android.HiltAndroidApp
import io.github.devziyad.tether.backend.steam.SteamDiagnostics
import io.github.devziyad.tether.sync.RestoreRecovery
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltAndroidApp
class TetherApp : Application() {
    @Inject lateinit var recovery: Lazy<RestoreRecovery>

    override fun onCreate() {
        super.onCreate()
        // A restore that was cut off is repaired before anything else happens; a sync that comes first repairs too.
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch { recovery.get().repairAll() }
        // Debug builds only: JavaSteam's own log, to find out why a Steam connection fails.
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            SteamDiagnostics.forward { Log.d("TetherSteam", it) }
        }
    }
}
