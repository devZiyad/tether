// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.ui.game

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.github.devziyad.tether.core.data.repo.SnapshotsOnRemove

/**
 * The game page's "More" menu and the dialogs behind it: edit and remove for a hand-added game, hide and pause for
 * any game. Hiding and removing ask first; pausing is reversible at once and does not.
 */
@Suppress("LongParameterList") // one callback per menu item
@Composable
internal fun GameMenuButton(
    name: String,
    manual: Boolean,
    paused: Boolean,
    hasLocations: Boolean,
    onEdit: () -> Unit,
    onSetPaused: (Boolean) -> Unit,
    onHide: () -> Unit,
    onRemove: (SnapshotsOnRemove) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    var hiding by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }) { Text("More") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            val close = { open = false }
            if (manual) item("Edit game", close, onEdit)
            if (hasLocations) item(if (paused) "Resume syncing" else "Pause syncing", close) { onSetPaused(!paused) }
            item("Hide from library", close) { hiding = true }
            if (manual) item("Remove game…", close) { removing = true }
        }
    }
    if (hiding) {
        HideDialog(onDismiss = { hiding = false }) {
            hiding = false
            onHide()
        }
    }
    if (removing) {
        RemoveDialog(name, onDismiss = { removing = false }) { choice ->
            removing = false
            onRemove(choice)
        }
    }
}

@Composable
private fun item(
    label: String,
    dismiss: () -> Unit,
    action: () -> Unit,
) = DropdownMenuItem(
    text = { Text(label) },
    onClick = {
        dismiss()
        action()
    },
)

@Composable
internal fun PausedBanner(onResume: () -> Unit) {
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(MaterialTheme.colorScheme.tertiaryContainer)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Syncing is paused for this game.", style = MaterialTheme.typography.titleSmall)
            Text(
                "Neither your server nor Steam Cloud syncs it. Its files and snapshots are untouched, and " +
                    "nothing is deleted anywhere.",
            )
            OutlinedButton(onClick = onResume) { Text("Resume syncing") }
        }
    }
}

@Composable
internal fun HideDialog(
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Hide from the library?") },
        text = {
            Text(
                "The game leaves the list and stays hidden, even after a rescan. Nothing is deleted and syncing " +
                    "carries on as before. You can show it again under More, Hidden and removed games.",
            )
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text("Hide") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Asks whether to keep the game's snapshots when removing it. Keeping them is the default. */
@Composable
internal fun RemoveDialog(
    name: String,
    onDismiss: () -> Unit,
    onConfirm: (SnapshotsOnRemove) -> Unit,
) {
    var choice by remember { mutableStateOf(SnapshotsOnRemove.KEEP) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Remove \"$name\"?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Tether forgets this game, its save location and its Steam link. No save file is deleted: " +
                        "not on this device, not on your server and not in Steam Cloud. Syncing for it stops.",
                )
                Text("Its snapshots (Tether's own backups of the saves):", style = MaterialTheme.typography.titleSmall)
                Option(choice == SnapshotsOnRemove.KEEP, "Keep them (recommended)") { choice = SnapshotsOnRemove.KEEP }
                Option(choice == SnapshotsOnRemove.DISCARD, "Delete them too") { choice = SnapshotsOnRemove.DISCARD }
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(choice) }) { Text("Remove") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun Option(
    selected: Boolean,
    label: String,
    onSelect: () -> Unit,
) {
    Row(Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton, onClick = onSelect)) {
        RadioButton(selected = selected, onClick = null)
        Text(label, Modifier.padding(start = 8.dp))
    }
}
