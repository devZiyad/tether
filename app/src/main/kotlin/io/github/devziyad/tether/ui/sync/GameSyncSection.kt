// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.ui.sync

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import io.github.devziyad.tether.core.sync.Resolution
import io.github.devziyad.tether.sync.ConflictSide
import io.github.devziyad.tether.ui.common.CloseFirstDialog
import io.github.devziyad.tether.ui.common.formatDateTime
import io.github.devziyad.tether.ui.common.formatSize

/** "2 h 5 min" / "35 min" / "under a minute". */
fun formatPlaytime(millis: Long): String {
    val minutes = millis / MILLIS_PER_MINUTE
    return when {
        minutes < 1 -> "under a minute"
        minutes < MINUTES_PER_HOUR -> "$minutes min"
        else -> "${minutes / MINUTES_PER_HOUR} h ${minutes % MINUTES_PER_HOUR} min"
    }
}

private const val MILLIS_PER_MINUTE = 60_000L
private const val MINUTES_PER_HOUR = 60L

/** Sync status of one game, "Sync now", and the conflict prompt. */
@Composable
fun GameSyncSection(
    onMessage: (String) -> Unit,
    viewModel: GameSyncViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val status by viewModel.status.collectAsState()
    val steamStatus by viewModel.steamStatus.collectAsState()
    val conflict by viewModel.conflict.collectAsState()
    val sides by viewModel.sides.collectAsState()
    val busy by viewModel.busy.collectAsState()
    val toClose by viewModel.toClose.collectAsState()
    LaunchedEffect(Unit) { viewModel.messages.collect(onMessage) }

    val hasConflict = conflict != null
    Card(
        Modifier.fillMaxWidth(),
        colors =
            if (hasConflict) {
                CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
            } else {
                CardDefaults.cardColors()
            },
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Sync", style = MaterialTheme.typography.titleMedium)
            StatusLines(
                conflictWith = conflict?.remote,
                server = status?.let { it.lastSyncAt to it.lastResult },
                steam = steamStatus?.let { it.lastSyncAt to it.lastResult },
            )
            if (hasConflict) {
                Button(onClick = viewModel::openConflict, enabled = !busy) { Text("Choose which to keep") }
            }
            OutlinedButton(onClick = viewModel::syncNow, enabled = !busy) {
                Text(if (busy) "Working..." else "Sync now")
            }
        }
    }

    toClose?.let { CloseFirstDialog(it, onClosed = viewModel::gameIsClosed, onCancel = viewModel::cancelClose) }

    sides?.let { list ->
        ConflictDialog(
            sides = list,
            context = context,
            onResolve = viewModel::resolve,
            onDismiss = viewModel::closeConflict,
        )
    }
}

/**
 * What the last sync did, per remote: the server and Steam Cloud each keep their own record, so each gets its own
 * line, and a game that synced only through Steam no longer reads "not synced yet".
 */
@Composable
private fun StatusLines(
    conflictWith: String?,
    server: Pair<Long?, String?>?,
    steam: Pair<Long?, String?>?,
) {
    val lines =
        listOfNotNull(
            line("your server", server),
            line("Steam Cloud", steam),
        )
    when {
        conflictWith != null -> Text(SyncText.conflictBanner(conflictWith))
        lines.isEmpty() -> Text("Not synced yet on this device.")
        else -> lines.forEach { Text(it) }
    }
}

private fun line(
    remote: String,
    state: Pair<Long?, String?>?,
): String? {
    val at = state?.first ?: return null
    return SyncText.statusLine(remote, DateUtils.getRelativeTimeSpanString(at).toString(), state.second)
}

@Composable
private fun ConflictDialog(
    sides: List<ConflictSide>,
    context: android.content.Context,
    onResolve: (Resolution) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Which save do you want to keep?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    "Whatever you choose, the other saves stay in your snapshot history, and your current save is " +
                        "snapshotted first.",
                    style = MaterialTheme.typography.bodySmall,
                )
                sides.forEach { side -> SideCard(side, context, onResolve) }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onDismiss) { Text("Decide later") } },
    )
}

@Composable
private fun SideCard(
    side: ConflictSide,
    context: android.content.Context,
    onResolve: (Resolution) -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(side.device, style = MaterialTheme.typography.titleSmall)
            Text(side.time?.let { "Saved ${formatDateTime(context, it)}" } ?: "Time unknown")
            Text(side.bytes?.let { formatSize(context, it) } ?: "Size unknown")
            val where = if (side.head == null) "this device" else side.device
            Text(side.playtimeMillis?.let { "Played ${formatPlaytime(it)} on $where" } ?: "Playtime unknown")
            val head = side.head
            if (head == null) {
                Button(onClick = { onResolve(Resolution.KeepLocal) }) { Text("Keep this device's save") }
            } else {
                Button(onClick = { onResolve(Resolution.KeepRemote(head)) }) { Text("Keep this one") }
                OutlinedButton(onClick = { onResolve(Resolution.KeepBoth(head)) }) {
                    Text("Keep this one, and also keep mine")
                }
            }
        }
    }
}
