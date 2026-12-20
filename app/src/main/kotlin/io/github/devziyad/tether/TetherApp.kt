// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether

import android.app.Application
import android.content.pm.ApplicationInfo
import android.util.Log
import dagger.hilt.android.HiltAndroidApp
import io.github.devziyad.tether.backend.steam.SteamDiagnostics

@HiltAndroidApp
class TetherApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // Debug builds only: JavaSteam's own log, to find out why a Steam connection fails.
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            SteamDiagnostics.forward { Log.d("TetherSteam", it) }
        }
    }
}
