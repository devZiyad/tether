// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.ui.managed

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
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import io.github.devziyad.tether.core.data.dao.ManagedRow

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ManagedGamesScreen(
    onBack: () -> Unit,
    viewModel: ManagedGamesViewModel = hiltViewModel(),
) {
    val rows by viewModel.rows.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    var forgetting by remember { mutableStateOf<ManagedRow?>(null) }
    LaunchedEffect(Unit) { viewModel.messages.collect { snackbar.showSnackbar(it) } }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Hidden and removed games") },
                navigationIcon = { IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(
            Modifier.padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (rows.isEmpty()) {
                item { Text("Nothing here. Games you hide, pause or remove show up on this page, so you can undo it.") }
            }
            items(rows, key = { it.gameId }) { row ->
                ManagedCard(row, viewModel::show, viewModel::resume) { forgetting = row }
            }
        }
    }

    forgetting?.let { row ->
        AlertDialog(
            onDismissRequest = { forgetting = null },
            title = { Text("Delete the snapshots of \"${row.name}\"?") },
            text = {
                Text(
                    "Tether's own backups of this game (${row.snapshotCount}) are deleted, and the game is " +
                        "forgotten for good. No save file on this device, your server or Steam Cloud is touched.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.forget(row)
                    forgetting = null
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { forgetting = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun ManagedCard(
    row: ManagedRow,
    onShow: (ManagedRow) -> Unit,
    onResume: (ManagedRow) -> Unit,
    onForget: () -> Unit,
) {
    val removed = row.hidden && row.locationCount == 0
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(row.name, style = MaterialTheme.typography.titleMedium)
            Text(
                listOfNotNull(
                    when {
                        removed -> "Removed: ${row.snapshotCount} snapshot(s) kept"
                        row.hidden -> "Hidden from the library"
                        else -> null
                    },
                    "Syncing paused".takeIf { row.syncPaused },
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
            )
            Row {
                if (row.hidden && !removed) TextButton(onClick = { onShow(row) }) { Text("Show in library") }
                if (row.syncPaused) TextButton(onClick = { onResume(row) }) { Text("Resume syncing") }
                if (removed) TextButton(onClick = onForget) { Text("Delete snapshots and forget") }
            }
        }
    }
}
