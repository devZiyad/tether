// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.ui.steam

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import io.github.devziyad.tether.backend.steam.LinkIssue
import io.github.devziyad.tether.backend.steam.NearMatches
import io.github.devziyad.tether.backend.steam.SteamAccess
import io.github.devziyad.tether.ui.common.LabelledSwitch
import io.github.devziyad.tether.ui.common.rememberNotificationRequest

/** The "On Steam" label for how the signed-in account can use a game. Null means nothing to say. */
fun steamBadge(
    access: SteamAccess?,
    problem: String? = null,
): String? =
    when (access) {
        SteamAccess.OWNED -> "On Steam: you own this game"
        SteamAccess.BORROWED -> "On Steam: available through family sharing"
        SteamAccess.NOT_OWNED -> "This game is on Steam, but your account does not have it"
        null -> problem?.let { "Could not check whether you own this game: $it" }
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
    val askNotifications = rememberNotificationRequest()
    LaunchedEffect(message) {
        message?.let {
            onMessage(it)
            viewModel.dismissMessage()
        }
    }
    val nearMatches by viewModel.nearMatches.collectAsState()
    LaunchedEffect(Unit) { viewModel.refreshNearMatches() }
    val steam = ui ?: return
    var editing by remember { mutableStateOf(false) }
    var unlinking by remember { mutableStateOf(false) }
    if (steam.manual && (steam.appId == null || editing)) {
        LinkForm(steam, viewModel, busy) { editing = false }
        return
    }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Steam Cloud", style = MaterialTheme.typography.titleMedium)
            steamBadge(steam.access, steam.accessProblem)?.let { Text(it) }
            if (steam.manual) ManualLinkInfo(steam, onEdit = { editing = true }, onUnlink = { unlinking = true })
            LabelledSwitch(
                "Sync this game's saves with Steam Cloud",
                steam.enabled,
                onChange = {
                    viewModel.setEnabled(it)
                    if (it) askNotifications()
                },
            )
            UnfinishedUploadWarning()
            Text(
                "Off by default. Needs a Steam sign-in (Sync, then Steam account). Deleting a save on this device " +
                    "never deletes it in Steam Cloud. In the background Tether only uploads; a newer save comes here " +
                    "with Play, a start from a frontend, or Sync now.",
                style = MaterialTheme.typography.bodySmall,
            )
            NearMatches.warning(nearMatches)?.let {
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            PresenceRows(steam, viewModel::setPresence)
            CloudRemovalButton(viewModel::loadCloudFiles)
        }
    }
    if (unlinking) {
        UnlinkDialog(onDismiss = { unlinking = false }) {
            unlinking = false
            viewModel.unlink()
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

/** Tether does not notice an upload another machine has not finished (docs/steam.md), so the user has to. */
@Composable
fun UnfinishedUploadWarning() {
    Text(
        "Before you play here, let Steam on your PC finish uploading this game's save. " +
            "Tether cannot tell if it has not.",
        style = MaterialTheme.typography.bodyMedium,
    )
}

/**
 * Starts the removal of files from Steam Cloud. Disabled: removing was never tried against Steam and the Steam adapter
 * refuses it, so without this the user would only find out after choosing files and confirming.
 */
@Composable
fun CloudRemovalButton(onClick: () -> Unit) {
    OutlinedButton(onClick, enabled = false) { Text("Remove files from Steam Cloud…") }
    Text(
        "Not available yet: removing files from Steam Cloud has not been tested with Steam.",
        style = MaterialTheme.typography.bodySmall,
    )
}

/**
 * The presence switch: only selectable for a game the account owns (borrowed ones wait for V9, ADR 0007). It says that
 * nobody has tried it yet; remove that once the deferred checks of Phase 3 passed.
 */
@Composable
internal fun PresenceRows(
    steam: GameSteamUi,
    onChange: (Boolean) -> Unit,
) {
    val canReport = steam.access == SteamAccess.OWNED
    LabelledSwitch(
        "Show on Steam that I'm playing this game",
        steam.presence && canReport,
        onChange,
        enabled = canReport,
    )
    Text(
        "Never tested with Steam: it may not show, or may not count playtime.",
        style = MaterialTheme.typography.bodyMedium,
    )
    Text(
        when (steam.access) {
            SteamAccess.OWNED -> "Off by default. Reported only while a session that Tether started runs."
            SteamAccess.BORROWED -> "Not for family-shared games: the effect on the owner is untested."
            else -> "Needs a Steam sign-in with an account that owns this game."
        },
        style = MaterialTheme.typography.bodySmall,
    )
}

@Composable
private fun ManualLinkInfo(
    steam: GameSteamUi,
    onEdit: () -> Unit,
    onUnlink: () -> Unit,
) {
    val files =
        steam.files
            .orEmpty()
            .lines()
            .joinToString(", ")
    Text(
        "Linked to Steam app ${steam.appId}\nFolder: ${steam.root}\nFiles: $files",
        style = MaterialTheme.typography.bodySmall,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onEdit) { Text("Edit link") }
        OutlinedButton(onUnlink) { Text("Unlink") }
    }
}

@Composable
private fun UnlinkDialog(
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Unlink from Steam?") },
        text = {
            Text(
                "Tether stops syncing this game with Steam Cloud and forgets the link. Nothing is deleted from " +
                    "Steam Cloud or from this device.",
            )
        },
        confirmButton = { TextButton(onConfirm) { Text("Unlink") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
    )
}

/**
 * Links a manually added game to its Steam Cloud by hand: the app id, the cloud folder and the file patterns. Nothing
 * is saved until the user has previewed exactly these values against what Steam lists (needs a Steam sign-in), and a
 * link with no matching file or a doubtful folder is saved only after its warnings were shown.
 */
@Composable
private fun LinkForm(
    steam: GameSteamUi,
    viewModel: GameSteamViewModel,
    busy: Boolean,
    onDone: () -> Unit,
) {
    var appId by remember { mutableStateOf(steam.appId?.toString().orEmpty()) }
    var root by remember { mutableStateOf(steam.root.orEmpty()) }
    var files by remember { mutableStateOf(steam.files.orEmpty()) }
    val preview by viewModel.preview.collectAsState()
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Link to Steam Cloud", style = MaterialTheme.typography.titleMedium)
            Text(
                "Tether only ever touches the cloud files that match the folder and patterns you enter here. " +
                    "Use the values Steam shows for this game; they are not guessed.",
                style = MaterialTheme.typography.bodySmall,
            )
            GameSearch(viewModel, appId) { match ->
                appId = match.cloud.appId.toString()
                root = match.cloud.root
                files = match.cloud.files.joinToString("\n")
                viewModel.clearPreview()
            }
            OutlinedTextField(
                appId,
                {
                    appId = it
                    viewModel.clearPreview()
                },
                label = { Text("Steam app id") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
            OutlinedTextField(
                root,
                {
                    root = it
                    viewModel.clearPreview()
                },
                label = { Text("Cloud folder") },
                placeholder = { Text("%WinAppDataLocalLow%Studio/Game/") },
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                files,
                {
                    files = it
                    viewModel.clearPreview()
                },
                label = { Text("File patterns, one per line") },
                placeholder = { Text("user?.dat") },
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                "Patterns: * is any text, ? is one character, ** also crosses folders. Prefer exact shapes such as " +
                    "user?.dat over *.dat.",
                style = MaterialTheme.typography.bodySmall,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({ viewModel.previewLink(appId, root, files) }, enabled = !busy) { Text("Preview") }
                TextButton(onDone) { Text("Cancel") }
            }
            preview?.let { shown -> LinkPreviewBlock(shown, viewModel, onDone) }
        }
    }
}

@Composable
private fun LinkPreviewBlock(
    shown: LinkPreview,
    viewModel: GameSteamViewModel,
    onDone: () -> Unit,
) {
    val check = shown.check
    steamBadge(shown.access, shown.accessProblem)?.let { Text(it) }
    Text("Will sync (inside ${shown.root}):", style = MaterialTheme.typography.titleSmall)
    Text(if (check.willSync.isEmpty()) "nothing" else check.willSync.joinToString("\n"))
    Text("Never touched:", style = MaterialTheme.typography.titleSmall)
    val untouched = check.neverTouchedRelativeTo(shown.root)
    Text(if (untouched.isEmpty()) "nothing else" else untouched.joinToString("\n"))
    check.issues.forEach {
        val error = it is LinkIssue.Error
        Text(
            (if (error) "Error: " else "Warning: ") + it.text,
            color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.tertiary,
        )
    }
    val warned = check.issues.isNotEmpty()
    Button(
        {
            viewModel.saveLink()
            onDone()
        },
        enabled = check.canSave,
    ) { Text(if (warned) "Save anyway" else "Save link") }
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
