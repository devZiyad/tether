// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.ui.folders

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import io.github.devziyad.tether.core.model.FolderRole
import io.github.devziyad.tether.core.saf.SafFolders
import io.github.devziyad.tether.core.storage.FolderLevel
import io.github.devziyad.tether.ui.common.roleDescription
import io.github.devziyad.tether.ui.common.roleLabel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FoldersScreen(
    onBack: (() -> Unit)?,
    viewModel: FoldersViewModel = hiltViewModel(),
) {
    val items by viewModel.items.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    var pickingRole by rememberSaveable { mutableStateOf<FolderRole?>(null) }
    var choosingRole by rememberSaveable { mutableStateOf(false) }
    var removing by remember { mutableStateOf<FolderItem?>(null) }

    val launcher =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            val role = pickingRole
            if (uri != null && role != null) viewModel.add(uri, role)
            pickingRole = null
        }

    LaunchedEffect(Unit) { viewModel.messages.collect { snackbar.showSnackbar(it) } }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Folders") },
                navigationIcon = {
                    if (onBack != null) {
                        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { choosingRole = true },
                icon = { Icon(Icons.Default.Add, null) },
                text = { Text("Add folder") },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.padding(padding),
            contentPadding =
                androidx.compose.foundation.layout
                    .PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { Intro(viewModel.platformNote) }
            if (items.isEmpty()) {
                item { Text("No folders yet. Add the folder where RetroArch or a port keeps its saves.") }
            }
            items(items, key = { it.id }) { item -> FolderCard(item, onRemove = { removing = item }) }
        }
    }

    if (choosingRole) {
        RoleDialog(
            onDismiss = { choosingRole = false },
            onChosen = { role ->
                choosingRole = false
                pickingRole = role
                launcher.launch(SafFolders.primaryRootInitialUri())
            },
        )
    }
    removing?.let { item ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Remove \"${item.name}\"?") },
            text = { Text("Tether stops accessing this folder. Your files and existing snapshots are not deleted.") },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.remove(item)
                    removing = null
                }) { Text("Remove") }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun Intro(platformNote: String) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Give Tether access to your save folders", style = MaterialTheme.typography.titleMedium)
            Text(
                "Pick each folder once. Tether only reads and writes inside folders you grant, " +
                    "and never needs broad storage access.",
            )
            Text(platformNote, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun FolderCard(
    item: FolderItem,
    onRemove: () -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 4.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(item.name, style = MaterialTheme.typography.titleMedium)
                Text(roleLabel(item.role), style = MaterialTheme.typography.labelLarge)
                Text(item.path, style = MaterialTheme.typography.bodySmall)
                if (!item.accessible) {
                    Text(
                        "Access was revoked. Remove this folder and add it again.",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                item.assessment.message?.let {
                    val color =
                        if (item.assessment.level ==
                            FolderLevel.BLOCKED
                        ) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.tertiary
                        }
                    Text(it, color = color, style = MaterialTheme.typography.bodySmall)
                }
            }
            IconButton(onClick = onRemove) { Icon(Icons.Default.Delete, "Remove folder") }
        }
    }
}

@Composable
private fun RoleDialog(
    onDismiss: () -> Unit,
    onChosen: (FolderRole) -> Unit,
) {
    var selected by remember { mutableStateOf(FolderRole.RETROARCH_SAVES) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("What is in this folder?") },
        text = {
            Column {
                FolderRole.entries.forEach { role ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .selectable(selected = role == selected, role = Role.RadioButton) {
                                selected =
                                    role
                            }.padding(vertical = 6.dp),
                    ) {
                        RadioButton(selected = role == selected, onClick = null)
                        Column(Modifier.padding(start = 12.dp)) {
                            Text(roleLabel(role), style = MaterialTheme.typography.titleSmall)
                            Text(roleDescription(role), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onChosen(selected) }) { Text("Choose folder") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
