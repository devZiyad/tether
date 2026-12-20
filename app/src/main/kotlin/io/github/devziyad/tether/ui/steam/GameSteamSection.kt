// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.ui.steam

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import io.github.devziyad.tether.backend.steam.SteamAccess

/** The "On Steam" label for how the signed-in account can use a game. Null means nothing to say. */
fun steamBadge(access: SteamAccess?): String? =
    when (access) {
        SteamAccess.OWNED -> "On Steam: you own this game"
        SteamAccess.BORROWED -> "On Steam: available through family sharing"
        SteamAccess.NOT_OWNED -> "This game is on Steam, but your account does not have it"
        null -> null
    }

/**
 * Steam Cloud for one game: the "On Steam" badge, the opt-in switch (off by default) and the explicit removal of files
 * from Steam Cloud. Shown only for games whose registry profile has a `steamCloud` entry.
 */
@Composable
fun GameSteamSection(
    onMessage: (String) -> Unit,
    viewModel: GameSteamViewModel = hiltViewModel(),
) {
    val ui by viewModel.ui.collectAsState()
    val message by viewModel.message.collectAsState()
    val files by viewModel.cloudFiles.collectAsState()
    val busy by viewModel.busy.collectAsState()
    var confirming by remember { mutableStateOf<Set<String>?>(null) }
    LaunchedEffect(message) {
        message?.let {
            onMessage(it)
            viewModel.dismissMessage()
        }
    }
    val steam = ui ?: return
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Steam Cloud", style = MaterialTheme.typography.titleMedium)
            steamBadge(steam.access)?.let { Text(it) }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Switch(steam.enabled, viewModel::setEnabled)
                Text("Sync this game's saves with Steam Cloud")
            }
            Text(
                "Off by default. Needs a Steam sign-in (Sync, then Steam account). Deleting a save on this device " +
                    "never deletes it in Steam Cloud.",
                style = MaterialTheme.typography.bodySmall,
            )
            val canReport = steam.access == SteamAccess.OWNED
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Switch(steam.presence && canReport, viewModel::setPresence, enabled = canReport)
                Text("Show on Steam that I'm playing this game")
            }
            Text(
                when (steam.access) {
                    SteamAccess.OWNED -> "Off by default. Reported only while a session that Tether started runs."
                    SteamAccess.BORROWED -> "Not for family-shared games: the effect on the owner is untested."
                    else -> "Needs a Steam sign-in with an account that owns this game."
                },
                style = MaterialTheme.typography.bodySmall,
            )
            OutlinedButton(viewModel::loadCloudFiles, enabled = !busy) { Text("Remove files from Steam Cloud…") }
        }
    }
    files?.let { names -> RemovalPicker(names, onCancel = viewModel::closeRemoval) { confirming = it } }
    confirming?.let { chosen ->
        AlertDialog(
            onDismissRequest = { confirming = null },
            title = { Text("Remove from Steam Cloud?") },
            text = {
                Text(
                    "This removes ${chosen.size} file(s) from Steam Cloud for everyone who uses this account, " +
                        "including your PC. Tether first keeps a copy of what is in Steam Cloud now, in this game's " +
                        "History. Files on this device are not touched.\n\n" + chosen.sorted().joinToString("\n"),
                )
            },
            confirmButton = {
                TextButton({
                    viewModel.remove(chosen)
                    confirming = null
                }) { Text("Remove") }
            },
            dismissButton = { TextButton({ confirming = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun RemovalPicker(
    names: List<String>,
    onCancel: () -> Unit,
    onChosen: (Set<String>) -> Unit,
) {
    var picked by remember { mutableStateOf(emptySet<String>()) }
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("Choose files to remove") },
        text = {
            if (names.isEmpty()) {
                Text("Steam Cloud holds no files for this game.")
            } else {
                Column {
                    names.forEach { name ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(name in picked, { on -> picked = if (on) picked + name else picked - name })
                            Text(name)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton({ onChosen(picked) }, enabled = picked.isNotEmpty()) { Text("Continue") }
        },
        dismissButton = { TextButton(onCancel) { Text("Cancel") } },
    )
}
