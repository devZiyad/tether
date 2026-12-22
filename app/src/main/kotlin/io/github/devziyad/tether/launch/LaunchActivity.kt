// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.launch

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dagger.hilt.android.AndroidEntryPoint
import io.github.devziyad.tether.MainActivity
import io.github.devziyad.tether.ui.theme.TetherTheme

/**
 * Entry point of [SyncThenLaunch.ACTION]: syncs, then starts the game's runner. Exported so that frontends can call it;
 * [LaunchPlanner] refuses anything that is not a registry runner.
 */
@AndroidEntryPoint
class LaunchActivity : ComponentActivity() {
    internal val viewModel: LaunchViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        viewModel.start(intent) // ignored if this view model already has a request (rotation)
        setContent {
            TetherTheme {
                val state by viewModel.ui.collectAsState()
                val actions =
                    LaunchActions(
                        launchAnyway = viewModel::launchAnyway,
                        retry = viewModel::retry,
                        gameIsClosed = viewModel::gameIsClosed,
                        openTether = {
                            startActivity(Intent(this, MainActivity::class.java))
                            finish()
                        },
                        close = ::finish,
                        go = ::startAndFinish,
                    )
                LaunchContent(state, actions)
            }
        }
    }

    /** A second request while this screen is open (`singleTop`): it takes the place of the first. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        viewModel.replace(intent)
    }

    private fun startAndFinish(target: Intent) {
        val problem = startGame(this, target)
        if (problem == null) finish() else viewModel.startFailed(problem)
    }
}

private class LaunchActions(
    val launchAnyway: () -> Unit,
    val retry: () -> Unit,
    val gameIsClosed: () -> Unit,
    val openTether: () -> Unit,
    val close: () -> Unit,
    val go: (Intent) -> Unit,
)

@Composable
private fun LaunchContent(
    state: LaunchUi,
    actions: LaunchActions,
) {
    Surface(color = MaterialTheme.colorScheme.background) {
        when (state) {
            LaunchUi.Planning -> Progress("Getting ready...")
            is LaunchUi.Syncing -> Progress("Syncing saves for ${state.title}...")
            is LaunchUi.Go -> LaunchedEffect(state) { actions.go(state.intent) }
            is LaunchUi.Refused ->
                Choice("Not started", state.reason, confirm = "Close" to actions.close)
            is LaunchUi.Problem -> Problem(state, actions)
        }
    }
}

@Composable
private fun Problem(
    state: LaunchUi.Problem,
    actions: LaunchActions,
) {
    if (state.kind == ProblemKind.CLOSE_GAME) {
        Choice(
            title = "Is ${state.title} closed?",
            text = state.message,
            confirm = "It is closed, get the newer save" to actions.gameIsClosed,
            secondary = "Start with this device's save" to actions.launchAnyway,
            dismiss = "Cancel" to actions.close,
        )
    } else {
        Choice(
            title = "Could not finish syncing ${state.title}",
            text = state.message,
            confirm = "Start anyway" to actions.launchAnyway,
            secondary =
                when (state.kind) {
                    ProblemKind.CONFLICT -> "Open Tether" to actions.openTether
                    else -> "Try again" to actions.retry
                },
            dismiss = "Cancel" to actions.close,
        )
    }
}

@Composable
private fun Progress(text: String) {
    Column(
        Modifier.padding(32.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CircularProgressIndicator()
        Text(text)
    }
}

@Composable
private fun Choice(
    title: String,
    text: String,
    confirm: Pair<String, () -> Unit>,
    secondary: Pair<String, () -> Unit>? = null,
    dismiss: Pair<String, () -> Unit>? = null,
) {
    AlertDialog(
        onDismissRequest = { (dismiss ?: confirm).second() },
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = { TextButton(confirm.second) { Text(confirm.first) } },
        dismissButton = {
            Column {
                secondary?.let { TextButton(it.second) { Text(it.first) } }
                dismiss?.let { TextButton(it.second) { Text(it.first) } }
            }
        },
    )
}
