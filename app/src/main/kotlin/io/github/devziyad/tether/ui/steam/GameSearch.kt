// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.ui.steam

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import io.github.devziyad.tether.core.registry.GameRequest
import io.github.devziyad.tether.core.registry.GameRequestLink
import io.github.devziyad.tether.core.registry.SteamMatch

/**
 * Finds a game by name in the registry and fills the link form from it, so nobody has to type an app id or a cloud
 * folder. A game the registry does not know can be requested: that opens a prefilled page in the browser, and the user
 * reads and sends it themselves. If the registry already lists an open request for the typed app id, it says so.
 */
@Composable
internal fun GameSearch(
    viewModel: GameSteamViewModel,
    appIdText: String,
    onPick: (SteamMatch) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val matches by viewModel.matches.collectAsState()
    val request by viewModel.request.collectAsState()
    LaunchedEffect(appIdText) { viewModel.lookupRequest(appIdText) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        OutlinedTextField(
            query,
            {
                query = it
                viewModel.search(it)
            },
            label = { Text("Search the registry by game name") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        matches.forEach { match ->
            TextButton({ onPick(match) }, Modifier.fillMaxWidth()) {
                Text("${match.name} (Steam app ${match.cloud.appId})")
            }
        }
        if (query.isNotBlank() && matches.isEmpty()) NotInRegistry(query, appIdText, request)
    }
}

@Composable
private fun NotInRegistry(
    query: String,
    appIdText: String,
    request: GameRequest?,
) {
    val open = LocalUriHandler.current
    if (request != null) {
        val inProgress = request.state == GameRequest.STATE_IN_PROGRESS
        val status = if (inProgress) "being worked on" else "waiting for a volunteer"
        Text("Already requested: $status.", style = MaterialTheme.typography.bodySmall)
        OutlinedButton({ open.openUri(request.issue) }) { Text("Open the request") }
    } else {
        Text(
            "The registry has no game with this name yet. You can still enter the values by hand below, or ask for " +
                "it. Asking opens a page in your browser with the name filled in; nothing is sent until you do.",
            style = MaterialTheme.typography.bodySmall,
        )
        OutlinedButton({ open.openUri(GameRequestLink.newRequest(query, appIdText.trim().toLongOrNull())) }) {
            Text("Request this game")
        }
    }
}
