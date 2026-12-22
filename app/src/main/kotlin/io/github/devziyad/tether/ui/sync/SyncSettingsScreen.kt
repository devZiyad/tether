// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.ui.sync

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import io.github.devziyad.tether.core.data.entity.DeviceEntity
import io.github.devziyad.tether.core.sync.ServerTestResult
import io.github.devziyad.tether.data.SyncSettingsView
import io.github.devziyad.tether.ui.common.formatDateTime
import io.github.devziyad.tether.ui.common.rememberNotificationRequest
import kotlinx.coroutines.launch

/** What the user is typing. It is filled once from the saved settings and then belongs to the user. */
@Stable
private class FormState {
    var url by mutableStateOf("")
    var user by mutableStateOf("")
    var password by mutableStateOf("")
    var deviceName by mutableStateOf("")
    var urlError by mutableStateOf<String?>(null)
    var formError by mutableStateOf<String?>(null)
    private var loaded = false

    fun loadOnce(saved: SyncSettingsView) {
        if (loaded) return
        url = saved.url
        user = saved.user
        deviceName = saved.deviceName
        loaded = true
    }

    fun toForm() = SyncForm(url, user, password, deviceName)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SyncSettingsScreen(
    onBack: () -> Unit,
    onOpenLog: () -> Unit,
    onOpenSteam: () -> Unit,
    viewModel: SyncSettingsViewModel = hiltViewModel(),
) {
    val saved by viewModel.settings.collectAsState()
    val devices by viewModel.devices.collectAsState()
    val busy by viewModel.busy.collectAsState()
    val testResult by viewModel.testResult.collectAsState()
    val message by viewModel.message.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    val form = remember { FormState() }
    var retiring by remember { mutableStateOf<DeviceEntity?>(null) }
    var signingOut by remember { mutableStateOf(false) }

    LaunchedEffect(saved) { saved?.let(form::loadOnce) }
    LaunchedEffect(message) {
        message?.let {
            snackbar.showSnackbar(it)
            viewModel.dismissMessage()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Sync") },
                navigationIcon = { IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(
            Modifier.padding(padding).padding(16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ServerForm(form, saved, busy, viewModel)
            testResult?.let { TestSteps(it) }
            HorizontalDivider()
            SessionSection()
            HorizontalDivider()
            OutlinedButton(onClick = onOpenLog) { Text("Sync log and \"Sync all\"") }
            OutlinedButton(onClick = onOpenSteam) { Text("Steam account (unofficial, off by default)") }
            HorizontalDivider()
            Text("Devices", style = MaterialTheme.typography.titleMedium)
            if (devices.isEmpty()) Text("Run \"Test server\" to see the devices that share this server.")
            devices.forEach { DeviceRow(it, enabled = !busy, onRetire = { retiring = it }) }
            HorizontalDivider()
            OutlinedButton(onClick = { signingOut = true }, enabled = !busy && saved?.url?.isNotEmpty() == true) {
                Text("Sign out on this device")
            }
        }
    }

    retiring?.let { device ->
        RetireDialog(
            device = device,
            onConfirm = {
                viewModel.retire(device.deviceId)
                retiring = null
            },
            onDismiss = { retiring = null },
        )
    }
    if (signingOut) {
        SignOutDialog(
            onConfirm = {
                viewModel.signOut()
                form.url = ""
                form.user = ""
                form.password = ""
                signingOut = false
            },
            onDismiss = { signingOut = false },
        )
    }
}

@Composable
private fun ServerForm(
    form: FormState,
    saved: SyncSettingsView?,
    busy: Boolean,
    viewModel: SyncSettingsViewModel,
) {
    val scope = rememberCoroutineScope()
    val askNotifications = rememberNotificationRequest()
    Text("WebDAV server", style = MaterialTheme.typography.titleMedium)
    Text(
        "Tether keeps your saves in sync through a WebDAV server you control (Nextcloud, a home server, ...). " +
            "In the background it only uploads; a newer save from another device replaces the one here only when you " +
            "use Play, start the game from a frontend, or tap Sync now. Your user name and password are stored " +
            "encrypted on this device.",
        style = MaterialTheme.typography.bodyMedium,
    )
    if (saved?.credentialsUnreadable == true) {
        Text(
            "The saved login can no longer be read on this device. Enter the password again and save.",
            color = MaterialTheme.colorScheme.error,
        )
    }
    OutlinedTextField(
        value = form.url,
        onValueChange = {
            form.url = it
            form.urlError = null
        },
        label = { Text("Server address") },
        placeholder = { Text("https://cloud.example.org/remote.php/dav/files/me") },
        supportingText = {
            Text(
                form.urlError ?: "https:// anywhere, or http:// only for devices on your own network",
            )
        },
        isError = form.urlError != null,
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = form.user,
        onValueChange = { form.user = it },
        label = { Text("User name") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = form.password,
        onValueChange = { form.password = it },
        label = { Text("Password") },
        supportingText = { if (saved?.hasPassword == true) Text("Leave empty to keep the saved password") },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = form.deviceName,
        onValueChange = { form.deviceName = it },
        label = { Text("This device's name") },
        supportingText = { Text("Shown to your other devices, for example in conflicts") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    form.formError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Button(
            enabled = !busy,
            onClick = {
                scope.launch {
                    val problem = viewModel.save(form.toForm())
                    form.urlError = viewModel.checkUrl(form.url)
                    form.formError = problem.takeIf { form.urlError == null }
                    if (problem == null) {
                        form.password = ""
                        askNotifications()
                    }
                }
            },
        ) { Text("Save") }
        OutlinedButton(
            enabled = !busy,
            onClick = {
                form.urlError = viewModel.checkUrl(form.url)
                if (form.urlError == null) viewModel.test(form.toForm())
            },
        ) { Text("Test server") }
        if (busy) CircularProgressIndicator(Modifier.padding(start = 4.dp))
    }
}

@Composable
private fun TestSteps(result: ServerTestResult) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        result.steps.forEach { step ->
            val color = if (step.ok) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error
            Text((if (step.ok) "✓ " else "✗ ") + step.title + ": " + step.detail, color = color)
        }
    }
}

@Composable
private fun DeviceRow(
    device: DeviceEntity,
    enabled: Boolean,
    onRetire: () -> Unit,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            val tags = listOfNotNull("this device".takeIf { device.isThisDevice }, "retired".takeIf { device.retired })
            Text(device.name + if (tags.isEmpty()) "" else " (${tags.joinToString(", ")})")
            Text(
                "Last seen " + formatDateTime(LocalContext.current, device.lastSeen),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (!device.isThisDevice && !device.retired) {
            TextButton(onClick = onRetire, enabled = enabled) { Text("Retire") }
        }
    }
}

@Composable
private fun RetireDialog(
    device: DeviceEntity,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Retire ${device.name}?") },
        text = {
            Text(
                "Use this for a device you no longer have or will not sync again. Its newest saves stop being " +
                    "compared with yours, so changes it made that were never merged will not show up as " +
                    "conflicts. Everything it already uploaded stays on the server.",
            )
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text("Retire") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun SignOutDialog(
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Sign out?") },
        text = {
            Text(
                "This device forgets the server and your login. Nothing on the server is deleted, and your " +
                    "other devices keep syncing.",
            )
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text("Sign out") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
