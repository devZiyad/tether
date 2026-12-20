// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import io.github.devziyad.tether.data.AppSettings
import io.github.devziyad.tether.session.SessionService
import io.github.devziyad.tether.sync.SyncWorker
import io.github.devziyad.tether.ui.TetherRoot
import io.github.devziyad.tether.ui.theme.TetherTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject lateinit var settings: AppSettings

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            TetherTheme {
                TetherRoot()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // The app is in the foreground here, so a service start is always allowed; this also recovers detection
        // after the system killed the service or the user just granted usage access.
        lifecycleScope.launch { SessionService.reconcile(this@MainActivity, settings.sessionDetection.first()) }
        SyncWorker.schedule(this) // idempotent; does nothing until a server is set up
    }
}
