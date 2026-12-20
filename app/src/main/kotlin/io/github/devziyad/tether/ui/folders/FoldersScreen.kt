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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import io.github.devziyad.tether.core.model.FolderBinding
import io.github.devziyad.tether.core.saf.SafFolders
import io.github.devziyad.tether.core.storage.FolderLevel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FoldersScreen(
    onBack: (() -> Unit)?,
    viewModel: FoldersViewModel = hiltViewModel(),
) {
    val items by viewModel.items.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    val choices by viewModel.choices.collectAsState()
    // The binding being picked a folder for, in its stored text form so it survives rotation.
    var pickingBinding by rememberSaveable { mutableStateOf<String?>(null) }
    var choosingRole by rememberSaveable { mutableStateOf(false) }
    var removing by remember { mutableStateOf<FolderItem?>(null) }
    var editing by remember { mutableStateOf<FolderItem?>(null) }

    val launcher =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            val binding = pickingBinding?.let(FolderBinding::decode)
            if (uri != null && binding != null) viewModel.add(uri, binding)
            pickingBinding = null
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
            items(items, key = { it.id }) { item ->
                FolderCard(item, onEdit = { editing = item }, onRemove = { removing = item })
            }
        }
    }

    if (choosingRole) {
        RoleDialog(
            choices = choices,
            onDismiss = { choosingRole = false },
            onChosen = { choice ->
                choosingRole = false
                pickingBinding = choice.binding.encode()
                launcher.launch(
                    choice.suggestedFolder?.let(SafFolders::primaryInitialUri) ?: SafFolders.primaryRootInitialUri(),
                )
            },
        )
    }
    editing?.let { item ->
        EditFolderDialog(
            item = item,
            choices = choices,
            onDismiss = { editing = null },
            onSave = { name, binding ->
                viewModel.edit(item, name, binding)
                editing = null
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
    onEdit: () -> Unit,
    onRemove: () -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 4.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(item.name, style = MaterialTheme.typography.titleMedium)
                Text(item.label, style = MaterialTheme.typography.labelLarge)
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
            IconButton(onClick = onEdit) { Icon(Icons.Default.Edit, "Edit folder") }
            IconButton(onClick = onRemove) { Icon(Icons.Default.Delete, "Remove folder") }
        }
    }
}

/** Renames a granted folder and/or changes what it is for. The folder on the device is never touched. */
@Composable
private fun EditFolderDialog(
    item: FolderItem,
    choices: List<FolderChoice>,
    onDismiss: () -> Unit,
    onSave: (String, FolderBinding) -> Unit,
) {
    var name by remember(item) { mutableStateOf(item.name) }
    var binding by remember(item) { mutableStateOf(item.binding) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit \"${item.name}\"") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    name,
                    { name = it },
                    label = { Text("Name in Tether") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text("What is in this folder?", style = MaterialTheme.typography.titleSmall)
                choices.forEach { choice ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .selectable(selected = choice.binding == binding, role = Role.RadioButton) {
                                binding = choice.binding
                            }.padding(vertical = 4.dp),
                    ) {
                        RadioButton(selected = choice.binding == binding, onClick = null)
                        Text(choice.label, Modifier.padding(start = 12.dp))
                    }
                }
                Text(
                    "Only Tether's list changes. Games are matched again under the new role: those no longer " +
                        "found leave the library (their snapshots stay) and games you added by hand are kept. " +
                        "No file is read, written or deleted by this.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        },
        confirmButton = { TextButton(onClick = { onSave(name, binding) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun RoleDialog(
    choices: List<FolderChoice>,
    onDismiss: () -> Unit,
    onChosen: (FolderChoice) -> Unit,
) {
    var selected by remember(choices) { mutableStateOf(choices.firstOrNull()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("What is in this folder?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                choices.forEach { choice ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .selectable(selected = choice == selected, role = Role.RadioButton) {
                                selected = choice
                            }.padding(vertical = 6.dp),
                    ) {
                        RadioButton(selected = choice == selected, onClick = null)
                        Column(Modifier.padding(start = 12.dp)) {
                            Text(choice.label, style = MaterialTheme.typography.titleSmall)
                            Text(choice.description, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { selected?.let(onChosen) }, enabled = selected != null) { Text("Choose folder") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
