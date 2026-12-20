// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.ui.registry

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import io.github.devziyad.tether.core.registry.RegistrySource
import io.github.devziyad.tether.ui.common.formatDateTime

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RegistryScreen(
    onBack: () -> Unit,
    viewModel: RegistryViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsState()
    val savedUrl by viewModel.url.collectAsState()
    val result by viewModel.result.collectAsState()
    val updating by viewModel.updating.collectAsState()
    var url by remember { mutableStateOf("") }
    val context = LocalContext.current
    LaunchedEffect(savedUrl) { if (url.isEmpty()) url = savedUrl }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Registry") },
                navigationIcon = { IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { padding ->
        Column(
            Modifier.padding(padding).padding(16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                "The registry is the community list of games and where they keep their saves. " +
                    "It works offline; updating only replaces it with a newer valid copy.",
            )
            state?.let { s ->
                val origin = if (s.source == RegistrySource.BUNDLED) "Bundled with the app" else "Downloaded"
                Text("Version: ${s.catalog.version}", style = MaterialTheme.typography.titleMedium)
                Text("$origin · ${s.catalog.games.size} games")
                s.fetchedAtMillis?.let { Text("Last updated ${formatDateTime(context, it)}") }
                s.warnings.forEach { Text(it, color = MaterialTheme.colorScheme.tertiary) }
            }
            OutlinedTextField(
                value = url,
                onValueChange = { url = it },
                label = { Text("Registry URL (https)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Button(onClick = { viewModel.update(url) }, enabled = !updating && url.isNotBlank()) {
                Text(if (updating) "Updating…" else "Update now")
            }
            result?.let { Text(it) }
        }
    }
}
