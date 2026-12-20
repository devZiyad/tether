// SPDX-License-Identifier: GPL-3.0-or-later

@file:Suppress("MatchingDeclarationName") // temporary: view model and card live together, deleted after Stage 3

package io.github.devziyad.tether.ui.steam

import android.content.pm.ApplicationInfo
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.devziyad.tether.sync.Stage2Trial
import io.github.devziyad.tether.sync.TrialReport
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * **TEMPORARY (Stage 2 of the real-Steam trial).** Delete this file with [Stage2Trial] and `SteamUploadGate` once
 * Stages 2 and 3 have passed. Shown only in debuggable builds.
 */
@HiltViewModel
class Stage2ViewModel
    @Inject
    constructor(
        savedState: SavedStateHandle,
        private val trial: Stage2Trial,
    ) : ViewModel() {
        private val gameId: String = checkNotNull(savedState["gameId"])
        private val _report = MutableStateFlow<TrialReport?>(null)
        private val _busy = MutableStateFlow(false)
        private var uploadUsed = false

        val report: StateFlow<TrialReport?> = _report.asStateFlow()
        val busy: StateFlow<Boolean> = _busy.asStateFlow()

        fun check() = run { trial.check(gameId) }

        /** One attempt per app run: the button is spent even if Steam refuses. */
        fun upload() {
            if (uploadUsed) return
            uploadUsed = true
            run { trial.upload(gameId) }
        }

        private fun run(step: suspend () -> TrialReport) {
            viewModelScope.launch {
                _busy.value = true
                try {
                    _report.value = step()
                } finally {
                    _busy.value = false
                }
            }
        }
    }

@Composable
fun Stage2Card(viewModel: Stage2ViewModel = hiltViewModel()) {
    val debuggable = LocalContext.current.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
    if (!debuggable) return
    val report by viewModel.report.collectAsState()
    val busy by viewModel.busy.collectAsState()
    var confirming by remember { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Stage 2 trial (debug build only)", style = MaterialTheme.typography.titleMedium)
            Text(
                "Temporary. The check only reads Steam (and keeps a snapshot). The upload writes one file, once.",
                style = MaterialTheme.typography.bodySmall,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(viewModel::check, enabled = !busy) { Text("1. Check") }
                Button({ confirming = true }, enabled = !busy && report?.canUpload == true) { Text("2. Upload once") }
            }
            report?.lines?.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
    }
    if (confirming) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text("Upload to the alt's Steam Cloud?") },
            text = {
                Text(
                    "This sends your local user1.dat to Steam Cloud, replacing the cloud's user1.dat. The cloud's " +
                        "current files were saved as a snapshot first. It happens once; there is no retry.",
                )
            },
            confirmButton = {
                TextButton({
                    confirming = false
                    viewModel.upload()
                }) { Text("Upload") }
            },
            dismissButton = { TextButton({ confirming = false }) { Text("Cancel") } },
        )
    }
}
