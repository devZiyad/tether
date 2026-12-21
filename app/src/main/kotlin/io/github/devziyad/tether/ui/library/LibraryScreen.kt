// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.ui.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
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
import io.github.devziyad.tether.core.data.dao.LibraryRow
import io.github.devziyad.tether.scan.ScanStatus
import io.github.devziyad.tether.ui.common.formatDateTime
import io.github.devziyad.tether.ui.common.formatSize
import io.github.devziyad.tether.ui.sync.formatPlaytime

@Suppress("LongParameterList") // one callback per destination the screen can open
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    onOpenGame: (String) -> Unit,
    onOpenFolders: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenSync: () -> Unit,
    onAddGame: () -> Unit,
    onOpenManaged: () -> Unit,
    viewModel: LibraryViewModel = hiltViewModel(),
) {
    val ui by viewModel.ui.collectAsState()
    val grid by viewModel.grid.collectAsState()
    val status by viewModel.scanStatus.collectAsState()
    val problems by viewModel.problems.collectAsState()
    val badges by viewModel.badges.collectAsState()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Tether") },
                actions = {
                    TextButton(onClick = viewModel::rescan, enabled = status !is ScanStatus.Running) { Text("Rescan") }
                    var menuOpen by remember { mutableStateOf(false) }
                    Box {
                        TextButton(onClick = { menuOpen = true }) { Text("More") }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            DropdownMenuItem(
                                text = { Text(if (grid) "Show as list" else "Show as grid") },
                                onClick = {
                                    menuOpen = false
                                    viewModel.toggleGrid()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Folders") },
                                onClick = {
                                    menuOpen = false
                                    onOpenFolders()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Hidden and removed games") },
                                onClick = {
                                    menuOpen = false
                                    onOpenManaged()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Sync") },
                                onClick = {
                                    menuOpen = false
                                    onOpenSync()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Registry") },
                                onClick = {
                                    menuOpen = false
                                    onOpenSettings()
                                },
                            )
                        }
                    }
                },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(onClick = onAddGame) { Text("Add game") }
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            (status as? ScanStatus.Running)?.let {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.padding(end = 12.dp))
                    Text(it.message)
                }
            }
            problems.forEach { p ->
                Text(
                    "${p.folderName}: ${p.error}",
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
            when (val state = ui) {
                LibraryUi.Loading -> Unit
                LibraryUi.NoFolders ->
                    Empty(
                        "No folders yet",
                        "Grant a save folder to see your games.",
                        "Add a folder",
                        onOpenFolders,
                    )
                is LibraryUi.Games ->
                    if (state.rows.isEmpty()) {
                        Empty(
                            "No games found",
                            "Nothing recognisable in your folders yet.",
                            "Add a game by hand",
                            onAddGame,
                        )
                    } else {
                        Games(state.rows, grid, badges, onOpenGame)
                    }
            }
        }
    }
}

@Composable
private fun Empty(
    title: String,
    body: String,
    action: String,
    onAction: () -> Unit,
) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(title, style = MaterialTheme.typography.titleLarge)
        Text(body)
        Button(onClick = onAction) { Text(action) }
    }
}

@Composable
private fun Games(
    rows: List<LibraryRow>,
    grid: Boolean,
    badges: Map<String, SyncBadge>,
    onOpen: (String) -> Unit,
) {
    if (grid) {
        LazyVerticalGrid(
            columns = GridCells.Adaptive(160.dp),
            contentPadding = PaddingValues(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) { items(rows, key = { it.gameId }) { GameCard(it, badges[it.gameId] ?: SyncBadge.LOCAL_ONLY, onOpen) } }
    } else {
        LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(rows, key = { it.gameId }) { GameCard(it, badges[it.gameId] ?: SyncBadge.LOCAL_ONLY, onOpen) }
        }
    }
}

@Composable
private fun GameCard(
    row: LibraryRow,
    badge: SyncBadge,
    onOpen: (String) -> Unit,
) {
    val context = LocalContext.current
    Card(Modifier.fillMaxWidth().clickable { onOpen(row.gameId) }) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(row.name, style = MaterialTheme.typography.titleMedium)
            Text(formatSize(context, row.totalBytes), style = MaterialTheme.typography.bodyMedium)
            Text(
                row.lastModified?.let { "Last modified ${formatDateTime(context, it)}" } ?: "No save files yet",
                style = MaterialTheme.typography.bodySmall,
            )
            if (row.playtimeMillis > 0) {
                Text(
                    "Played ${formatPlaytime(row.playtimeMillis)} on this device",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            AssistChip(
                onClick = { onOpen(row.gameId) },
                label = {
                    Text(
                        when (badge) {
                            SyncBadge.LOCAL_ONLY -> "Local only"
                            SyncBadge.SYNCED -> "Synced"
                            SyncBadge.CONFLICT -> "Needs your decision"
                        },
                    )
                },
            )
        }
    }
}
