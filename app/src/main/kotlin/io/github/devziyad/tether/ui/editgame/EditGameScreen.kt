// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.ui.editgame

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditGameScreen(
    onBack: () -> Unit,
    viewModel: EditGameViewModel = hiltViewModel(),
) {
    val start by viewModel.start.collectAsState()
    val folders by viewModel.folders.collectAsState()
    val outcome by viewModel.outcome.collectAsState()
    var name by remember(start) { mutableStateOf(start?.name.orEmpty()) }
    var folderId by remember(start) { mutableStateOf(start?.folderId ?: 0L) }
    var path by remember(start) { mutableStateOf(start?.rootPath.orEmpty()) }
    var patterns by remember(start) { mutableStateOf(start?.patterns.orEmpty()) }
    val form = EditForm(name, folderId, path, patterns)

    LaunchedEffect(outcome) {
        if (outcome == EditOutcome.Saved) {
            viewModel.clearOutcome()
            onBack()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Edit game") },
                navigationIcon = { IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { padding ->
        Column(
            Modifier.padding(padding).padding(16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                "Changing the folder, sub-folder or patterns points the game at other files. Tether forgets what " +
                    "it last agreed on with your server and Steam, and switches Steam Cloud off for this game until " +
                    "you turn it on again. No file is changed or deleted.",
            )
            OutlinedTextField(
                name,
                { name = it },
                label = { Text("Game name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Text("Folder", style = MaterialTheme.typography.titleSmall)
            folders.forEach { f ->
                Row(
                    Modifier.fillMaxWidth().selectable(f.id == folderId, role = Role.RadioButton) { folderId = f.id },
                ) {
                    RadioButton(selected = f.id == folderId, onClick = null)
                    Text(f.displayName, Modifier.padding(start = 8.dp))
                }
            }
            OutlinedTextField(
                path,
                { path = it },
                label = { Text("Sub-folder (optional)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                patterns,
                { patterns = it },
                label = { Text("File patterns, comma separated") },
                supportingText = { Text("* matches within a folder, ** across folders. Example: *.sav, slot*/**") },
                modifier = Modifier.fillMaxWidth(),
            )
            (outcome as? EditOutcome.Message)?.let {
                Text(
                    it.text,
                    color = if (it.error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                )
            }
            OutlinedButton(onClick = { viewModel.check(form) }) { Text("Check which files match") }
            Button(onClick = { viewModel.save(form) }, enabled = start != null) { Text("Save") }
        }
    }
}
