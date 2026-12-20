// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.ui.sync

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import io.github.devziyad.tether.session.UsageAccess
import kotlinx.coroutines.launch

/** "Play sessions": the switch, the usage-access permission flow and what the feature does and does not see. */
@Composable
fun SessionSection(viewModel: SessionSettingsViewModel = hiltViewModel()) {
    val context = LocalContext.current
    val enabled by viewModel.enabled.collectAsState()
    var granted by remember { mutableStateOf(UsageAccess.isGranted(context)) }
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        granted = UsageAccess.isGranted(context)
        viewModel.refresh()
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Play sessions", style = MaterialTheme.typography.titleMedium)
        Text(
            "Tether can notice when a game app from the registry (an emulator, Peanuts Native, ...) is opened and " +
                "closed, so it can sync your saves around play. It only sees whether those apps are in the " +
                "foreground, and when; nothing about any other app. A small notification stays visible while it runs.",
            style = MaterialTheme.typography.bodyMedium,
        )
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Detect play sessions", Modifier.weight(1f))
            Switch(
                checked = enabled,
                onCheckedChange = {
                    viewModel.setEnabled(it)
                    if (it && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                },
            )
        }
        if (enabled && !granted) {
            Text(
                "Usage access is needed. In the next screen choose Tether and allow usage access, then come back.",
                color = MaterialTheme.colorScheme.error,
            )
            OutlinedButton(onClick = { context.startActivity(UsageAccess.settingsIntent(context)) }) {
                Text("Open usage access settings")
            }
        } else if (enabled) {
            Text("Running. Apps are watched only while the screen is on.", style = MaterialTheme.typography.bodySmall)
        }
    }
}
