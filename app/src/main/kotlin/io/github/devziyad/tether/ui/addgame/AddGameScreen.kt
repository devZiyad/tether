// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.ui.addgame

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
import io.github.devziyad.tether.core.data.entity.GrantedFolderEntity
import io.github.devziyad.tether.ui.common.roleLabel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddGameScreen(
    onBack: () -> Unit,
    onAdded: (String) -> Unit,
    viewModel: AddGameViewModel = hiltViewModel(),
) {
    val folders by viewModel.folders.collectAsState()
    val outcome by viewModel.outcome.collectAsState()
    var name by remember { mutableStateOf("") }
    var folder by remember { mutableStateOf<GrantedFolderEntity?>(null) }
    var path by remember { mutableStateOf("") }
    var patterns by remember { mutableStateOf("**") }

    LaunchedEffect(outcome) {
        (outcome as? AddOutcome.Added)?.let {
            viewModel.clearOutcome()
            onAdded(it.gameId)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Add a game") },
                navigationIcon = { IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { padding ->
        Column(
            Modifier.padding(padding).padding(16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Tell Tether where a game keeps its saves. Pick one of your granted folders, then narrow it down.")
            OutlinedTextField(name, {
                name = it
            }, label = { Text("Game name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Text("Folder", style = MaterialTheme.typography.titleSmall)
            if (folders.isEmpty()) Text("No folders granted yet. Add one on the Folders screen first.")
            folders.forEach { f ->
                Row(Modifier.fillMaxWidth().selectable(f == folder, role = Role.RadioButton) { folder = f }) {
                    RadioButton(selected = f == folder, onClick = null)
                    Text("${f.displayName} (${roleLabel(f.role)})", Modifier.padding(start = 8.dp))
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
            (outcome as? AddOutcome.Invalid)?.let { Text(it.message, color = MaterialTheme.colorScheme.error) }
            Button(onClick = { viewModel.add(name, folder, path, patterns) }) { Text("Add game") }
        }
    }
}
