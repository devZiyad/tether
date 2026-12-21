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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import io.github.devziyad.tether.core.registry.GameRequestLink
import io.github.devziyad.tether.core.registry.SteamMatch

/**
 * Finds a game by name in the registry and fills the link form from it, so nobody has to type an app id or a cloud
 * folder. A game the registry does not know can be requested, in two steps that only open the browser: first a search
 * of the existing requests (so a request that is already there is seen and not repeated), then, if there is none,
 * the prefilled form. The user reads and sends it themselves; Tether sends nothing.
 */
@Composable
internal fun GameSearch(
    viewModel: GameSteamViewModel,
    appIdText: String,
    onPick: (SteamMatch) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val matches by viewModel.matches.collectAsState()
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
        if (query.isNotBlank() && matches.isEmpty()) NotInRegistry(query, appIdText)
    }
}

@Composable
private fun NotInRegistry(
    query: String,
    appIdText: String,
) {
    val open = LocalUriHandler.current
    val appId = appIdText.trim().toLongOrNull()
    var searched by remember { mutableStateOf(false) }
    Text(
        "The registry has no game with this name yet. You can still enter the values by hand below, or ask for it. " +
            "Asking first opens a search of the existing requests in your browser, so you do not repeat one. " +
            "Nothing is sent by Tether.",
        style = MaterialTheme.typography.bodySmall,
    )
    OutlinedButton({
        searched = true
        open.openUri(GameRequestLink.existingRequests(query, appId))
    }) { Text("Request this game") }
    if (searched) {
        Text(
            "Already requested? Open it and give it a 👍 (do not comment \"+1\"). Nothing there? Open the form: the " +
                "name and app id are filled in.",
            style = MaterialTheme.typography.bodySmall,
        )
        OutlinedButton({ open.openUri(GameRequestLink.newRequest(query, appId)) }) { Text("None found: open the form") }
    }
}
