// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.ui.common

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import io.github.devziyad.tether.sync.SaveGuard
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The question "is the game closed?", asked only when a save would really be replaced and Tether cannot be sure of it
 * (ADR 0008). Nothing was changed when it is asked; [confirm] runs the same action again.
 */
class CloseFirst(
    private val guard: SaveGuard,
) {
    private class Pending(
        val games: Map<String, String>,
        val action: suspend () -> Unit,
    )

    private var pending: Pending? = null
    private val _names = MutableStateFlow<List<String>?>(null)

    /** The names of the games to close, or null if nothing is asked. */
    val names: StateFlow<List<String>?> = _names.asStateFlow()

    /** Asks about [games] (id to name). [action] is what the user wanted, and may ask again. */
    fun ask(
        games: Map<String, String>,
        action: suspend () -> Unit,
    ) {
        pending = Pending(games, action)
        _names.value = games.values.toList()
    }

    fun cancel() {
        pending = null
        _names.value = null
    }

    /** The user says that the games are closed: runs the action. It still stops if one is seen opening again. */
    suspend fun confirm() {
        val asked = pending ?: return
        cancel()
        guard.closed(asked.games.keys, asked.action)
    }
}

/** [names] are the games to close. */
@Composable
fun CloseFirstDialog(
    names: List<String>,
    onClosed: () -> Unit,
    onCancel: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(if (names.size == 1) "Is ${names.single()} closed?" else "Are these games closed?") },
        text = { Text(closeFirstText(names)) },
        confirmButton = { TextButton(onClosed) { Text(if (names.size == 1) "It is closed" else "They are closed") } },
        dismissButton = { TextButton(onCancel) { Text("Cancel") } },
    )
}

internal fun closeFirstText(names: List<String>): String {
    val list = if (names.size == 1) "" else names.joinToString("\n", postfix = "\n\n")
    return list + "The save on this device is about to be replaced. Tether cannot be sure that the game is closed: a " +
        "game you left may only be paused, and could later write its old progress over the new save.\n\n" +
        "Close it completely (open the recent apps and swipe it away), then continue. Nothing has been changed yet."
}
