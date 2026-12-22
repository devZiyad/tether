// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.ui.game

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import io.github.devziyad.tether.core.data.entity.SaveLocationEntity
import io.github.devziyad.tether.core.data.entity.SnapshotEntity
import io.github.devziyad.tether.core.model.SnapshotReason
import io.github.devziyad.tether.launch.SyncThenLaunch
import io.github.devziyad.tether.ui.common.CloseFirstDialog
import io.github.devziyad.tether.ui.common.formatDateTime
import io.github.devziyad.tether.ui.common.formatSize
import io.github.devziyad.tether.ui.steam.GameSteamSection
import io.github.devziyad.tether.ui.sync.GameSyncSection
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GameScreen(
    onBack: () -> Unit,
    onEdit: () -> Unit,
    viewModel: GameViewModel = hiltViewModel(),
) {
    val game by viewModel.game.collectAsState()
    val manual by viewModel.manual.collectAsState()
    val identities by viewModel.identities.collectAsState()
    val locations by viewModel.locations.collectAsState()
    val history by viewModel.history.collectAsState()
    val files by viewModel.files.collectAsState()
    val busy by viewModel.busy.collectAsState()
    val broken by viewModel.broken.collectAsState()
    val toClose by viewModel.toClose.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    val playContext = LocalContext.current
    val scope = rememberCoroutineScope()
    var restoring by remember { mutableStateOf<SnapshotEntity?>(null) }

    LaunchedEffect(Unit) { viewModel.messages.collect { snackbar.showSnackbar(it) } }
    LaunchedEffect(Unit) { viewModel.left.collect { onBack() } }
    LaunchedEffect(locations) { viewModel.refreshFiles() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(game?.name ?: "Game") },
                navigationIcon = { IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = {
                    GameMenuButton(
                        name = game?.name.orEmpty(),
                        manual = manual,
                        paused = game?.syncPaused == true,
                        hasLocations = locations.isNotEmpty(),
                        onEdit = onEdit,
                        onSetPaused = viewModel::setSyncPaused,
                        onHide = viewModel::hide,
                        onRemove = viewModel::remove,
                    )
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(
            Modifier.padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (locations.isNotEmpty()) {
                item {
                    // Same "sync then launch" intent that frontends use: pulls first, then starts the runner.
                    Button(
                        onClick = { playContext.startActivity(SyncThenLaunch.forGame(playContext, viewModel.gameId)) },
                    ) {
                        Text("Play")
                    }
                }
            }
            broken?.let { reason -> item { BrokenSaveCard(reason, busy, onRepair = viewModel::repair) } }
            if (game?.syncPaused == true) {
                item {
                    PausedBanner(onResume = { viewModel.setSyncPaused(false) })
                }
            }
            if (locations.isNotEmpty()) {
                item { GameSyncSection(onMessage = { msg -> scope.launch { snackbar.showSnackbar(msg) } }) }
                item { GameSteamSection(onMessage = { msg -> scope.launch { snackbar.showSnackbar(msg) } }) }
            }
            if (identities.isNotEmpty()) {
                item { Section("Identity") }
                items(
                    identities,
                ) { Text("${it.type.name.lowercase()}: ${it.value}", style = MaterialTheme.typography.bodyMedium) }
            }
            item { Section("Save locations") }
            if (locations.isEmpty()) item { Text("No save location found for this game.") }
            items(locations, key = { it.id }) { loc ->
                LocationCard(loc, files[loc.id], busy, onSnapshot = { viewModel.snapshotNow(loc) })
            }
            item { Section("Snapshots") }
            if (history.isEmpty()) item { Text("No snapshots yet. Use \"Snapshot now\" before experimenting.") }
            items(history, key = { it.snapshotId }) { s ->
                SnapshotRow(s, busy, onRestore = { restoring = s }, onPin = { viewModel.setPinned(s, !s.pinned) })
            }
        }
    }

    toClose?.let { CloseFirstDialog(it, onClosed = viewModel::gameIsClosed, onCancel = viewModel::cancelClose) }

    restoring?.let { s ->
        val lock = locations.firstOrNull { it.id == s.locationId }?.takeIf { it.lockPath != null }
        RestoreDialog(s, lock, onDismiss = { restoring = null }) {
            viewModel.restore(s, lockConfirmed = lock != null)
            restoring = null
        }
    }
}

/** [lock] is the location if its runner shows a lock signal there. */
@Composable
private fun RestoreDialog(
    s: SnapshotEntity,
    lock: SaveLocationEntity?,
    onDismiss: () -> Unit,
    onRestore: () -> Unit,
) {
    val context = LocalContext.current
    val blocked = lock?.lockBlocks == true
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Restore this snapshot?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Files in this location will be replaced by the ${s.fileCount} files from " +
                        "${formatDateTime(context, s.createdAt)}, and files that are not part of the snapshot " +
                        "are removed. The current state is saved as a snapshot first, so you can undo this.",
                )
                lock?.let {
                    Text(
                        lockText(it) +
                            if (blocked) {
                                " Restoring is not possible while it exists."
                            } else {
                                " Close the runner first, or restore anyway."
                            },
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            if (!blocked) {
                TextButton(onRestore) { Text(if (lock != null) "Restore anyway" else "Restore") }
            }
        },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
    )
}

/** An interrupted restore that Tether could not repair by itself: the game may have used the save since. */
@Composable
private fun BrokenSaveCard(
    reason: String,
    busy: Boolean,
    onRepair: () -> Unit,
) {
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(reason)
            Text(
                "Repairing puts back the save from before the restore. The files that are there now are kept as a " +
                    "snapshot if they hold anything else.",
                style = MaterialTheme.typography.bodySmall,
            )
            Button(onRepair, enabled = !busy) { Text("Repair the save") }
        }
    }
}

/** Describes a runner's lock signal; the meaning is shown only if the runner profile documents it. */
private fun lockText(loc: SaveLocationEntity): String =
    "The runner has a lock signal here (${loc.lockPath})" +
        (loc.lockMeaning?.let { ": $it" } ?: ", so the game may be in use; what it means is not documented.")

@Composable
private fun Section(title: String) = Text(title, style = MaterialTheme.typography.titleMedium)

@Composable
private fun LocationCard(
    loc: SaveLocationEntity,
    listing: LocationFiles?,
    busy: Boolean,
    onSnapshot: () -> Unit,
) {
    val context = LocalContext.current
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(loc.runner + " · " + loc.format, style = MaterialTheme.typography.titleSmall)
            Text(loc.rootPath.ifEmpty { "(folder root)" }, style = MaterialTheme.typography.bodySmall)
            val total = listing?.files?.sumOf { it.size } ?: loc.totalBytes
            val count = listing?.files?.size ?: loc.fileCount
            Text("$count files, ${formatSize(context, total)}")
            listing?.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (loc.lockPath != null) Text(lockText(loc), color = MaterialTheme.colorScheme.tertiary)
            listing?.files?.forEach { f ->
                Text(
                    "${f.path} — ${formatSize(context, f.size)}, ${formatDateTime(context, f.mtime)}",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Button(onClick = onSnapshot, enabled = !busy) { Text("Snapshot now") }
        }
    }
}

@Composable
private fun SnapshotRow(
    s: SnapshotEntity,
    busy: Boolean,
    onRestore: () -> Unit,
    onPin: () -> Unit,
) {
    val context = LocalContext.current
    Card(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = 16.dp, top = 8.dp, bottom = 8.dp, end = 8.dp)) {
            Column(Modifier.weight(1f)) {
                Text(formatDateTime(context, s.createdAt), style = MaterialTheme.typography.titleSmall)
                Text(
                    "${s.reason.label()} · ${s.fileCount} files, ${formatSize(context, s.totalBytes)}" +
                        if (s.pinned) " · pinned" else "",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            TextButton(onClick = onPin) { Text(if (s.pinned) "Unpin" else "Pin") }
            OutlinedButton(onClick = onRestore, enabled = !busy) { Text("Restore") }
        }
    }
}

/** How a snapshot is described in the history. Exhaustive, so a new reason cannot silently read as "Manual". */
private fun SnapshotReason.label(): String =
    when (this) {
        SnapshotReason.MANUAL -> "Manual"
        SnapshotReason.PRE_RESTORE -> "Before a restore"
        SnapshotReason.SESSION_END -> "After playing"
        SnapshotReason.MANUAL_SYNC -> "Sync now"
        SnapshotReason.AUTO_SYNC -> "Background sync"
        SnapshotReason.MERGE -> "Conflict resolved"
        SnapshotReason.CONFLICT_COPY -> "Kept from a conflict"
        SnapshotReason.PRE_OVERWRITE_REMOTE -> "Steam Cloud before an upload"
        SnapshotReason.REMOTE_COPY -> "From Steam Cloud"
        SnapshotReason.UNKNOWN -> "Snapshot"
    }
