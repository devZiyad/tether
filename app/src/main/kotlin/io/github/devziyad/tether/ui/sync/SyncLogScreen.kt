// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.ui.sync

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import io.github.devziyad.tether.ui.common.CloseFirstDialog
import io.github.devziyad.tether.ui.common.formatDateTime

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SyncLogScreen(
    onBack: () -> Unit,
    viewModel: SyncLogViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val lines by viewModel.lines.collectAsState()
    val running by viewModel.running.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(Unit) { viewModel.messages.collect { snackbar.showSnackbar(it) } }
    val toClose by viewModel.toClose.collectAsState()
    toClose?.let { CloseFirstDialog(it, onClosed = viewModel::gamesAreClosed, onCancel = viewModel::cancelClose) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Sync log") },
                navigationIcon = { IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(Modifier.padding(padding).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(
                onClick = viewModel::syncAll,
                enabled = !running,
            ) { Text(if (running) "Syncing..." else "Sync all now") }
            if (lines.isEmpty()) Text("Nothing has happened yet.")
            LazyColumn(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(lines, key = { it.id }) { line ->
                    Column {
                        Text(line.detail, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "${formatDateTime(context, line.at)} · ${line.kind.name.lowercase().replace('_', ' ')}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        }
    }
}
