// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.ui.steam

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import io.github.devziyad.tether.backend.steam.GuardKind
import io.github.devziyad.tether.backend.steam.LoginState
import io.github.devziyad.tether.backend.steam.QrMatrix
import io.github.devziyad.tether.backend.steam.SteamAuthFailure
import io.github.devziyad.tether.backend.steam.SteamPause

/** What the disclosure says. It follows ADR 0007, section 6: unofficial, possible consequences, what is stored. */
internal const val DISCLOSURE =
    "Tether talks to Steam the way a third-party program, not Valve's own client. Valve has published no policy that " +
        "permits or forbids this. Possible consequences, from mild to severe: Steam asking you to confirm sign-ins " +
        "again, sign-ins being slowed down or refused, the account being locked until you reset the password, " +
        "community, trade or market restrictions, and in the worst case Valve restricting the account. Games are not " +
        "run, so VAC is not involved. Use an account you can afford to risk, and read Steam's Subscriber Agreement. " +
        "Tether never stores your password: it keeps only a sign-in token on this device, encrypted with a key in " +
        "the Android Keystore. Sign out deletes it here but does not cancel it on Steam's side: the sign-in stays " +
        "valid there until you remove this device in Steam's account security settings, so do that afterwards. " +
        "Everything is off until you switch it on for a game."

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SteamScreen(
    onBack: () -> Unit,
    viewModel: SteamViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsState()
    val qr by viewModel.qr.collectAsState()
    val accepted by viewModel.disclosureAccepted.collectAsState()
    val pause by viewModel.pause.collectAsState()
    var confirmSignOut by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Steam") },
                navigationIcon = { IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { padding ->
        Column(
            Modifier.padding(padding).padding(16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            pause?.let { Paused(it) }
            when (val s = state) {
                is LoginState.SignedIn -> SignedIn(s.accountName) { confirmSignOut = true }
                LoginState.Working -> Working(viewModel::cancel)
                is LoginState.ShowingQr -> QrLogin(qr, viewModel::cancel)
                is LoginState.NeedsGuard -> GuardPrompt(s, viewModel::submitCode, viewModel::cancel)
                else -> SignedOut(s, accepted, viewModel)
            }
        }
    }
    if (confirmSignOut) {
        AlertDialog(
            onDismissRequest = { confirmSignOut = false },
            title = { Text("Sign out of Steam?") },
            text = {
                Text(
                    "Tether deletes the sign-in from this device. It cannot yet tell Steam to cancel it, so remove " +
                        "this device in Steam's account security settings if you want it gone there too. Games stop " +
                        "syncing with Steam Cloud until you sign in again. Nothing is deleted from Steam Cloud or " +
                        "from this device.",
                )
            },
            confirmButton = {
                TextButton({
                    confirmSignOut = false
                    viewModel.signOut()
                }) { Text("Sign out") }
            },
            dismissButton = { TextButton({ confirmSignOut = false }) { Text("Cancel") } },
        )
    }
}

/** Restarting Tether does not end the pause, so the user has to be able to see it here. */
@Composable
private fun Paused(pause: SteamPause) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(pause.describe(), color = MaterialTheme.colorScheme.error)
            Text(
                "Until then Tether does not sync with Steam Cloud. Your saves stay on this device, and your own " +
                    "server is not affected.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun SignedIn(
    accountName: String,
    onSignOut: () -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Signed in", style = MaterialTheme.typography.titleMedium)
            Text("Account: $accountName")
            Text("Switch Steam Cloud sync on per game, on the game's page. It is off by default.")
            OutlinedButton(onSignOut) { Text("Sign out") }
        }
    }
}

@Composable
private fun Working(onCancel: () -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.size(24.dp))
        Text("Waiting for Steam…")
    }
    OutlinedButton(onCancel) { Text("Cancel") }
}

@Composable
private fun SignedOut(
    state: LoginState,
    accepted: Boolean,
    viewModel: SteamViewModel,
) {
    var ticked by remember { mutableStateOf(false) }
    var usePassword by remember { mutableStateOf(false) }
    if (state is LoginState.SignedOut && state.revokeFailed) {
        Card(Modifier.fillMaxWidth()) {
            Text(
                "Signed out here only. The sign-in is still valid on Steam's side: remove this device in " +
                    "Steam's account security settings.",
                Modifier.padding(16.dp),
            )
        }
    }
    (state as? LoginState.Failed)?.let {
        Text(failureText(it.reason), color = MaterialTheme.colorScheme.error)
        it.detail?.let { detail -> Text(detail, style = MaterialTheme.typography.bodySmall) }
    }
    if (!accepted) {
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Before you sign in", style = MaterialTheme.typography.titleMedium)
                Text(DISCLOSURE)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(ticked, { ticked = it })
                    Text("I understand and accept this")
                }
                Button(viewModel::acceptDisclosure, enabled = ticked) { Text("Continue") }
            }
        }
        return
    }
    if (usePassword) {
        PasswordForm(onSubmit = viewModel::startPassword, onBack = { usePassword = false })
    } else {
        Text("Scan a QR code with the Steam mobile app. Your password never enters Tether.")
        Button(viewModel::startQr) { Text("Sign in with a QR code") }
        TextButton({ usePassword = true }) { Text("Use account name and password instead") }
    }
}

@Composable
private fun QrLogin(
    qr: QrMatrix?,
    onCancel: () -> Unit,
) {
    Text("Open the Steam mobile app, choose to sign in with a QR code, and scan this. Approve the request.")
    if (qr != null) {
        Canvas(Modifier.size(QR_DP.dp).background(Color.White)) {
            val cell = size.width / qr.size
            for (y in 0 until qr.size) {
                for (x in 0 until qr.size) {
                    if (qr.dark(x, y)) drawRect(Color.Black, Offset(x * cell, y * cell), Size(cell + 1f, cell + 1f))
                }
            }
        }
    }
    OutlinedButton(onCancel) { Text("Cancel") }
}

@Composable
private fun PasswordForm(
    onSubmit: (String, String) -> Unit,
    onBack: () -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    OutlinedTextField(name, { name = it }, label = { Text("Account name") }, singleLine = true)
    OutlinedTextField(
        password,
        { password = it },
        label = { Text("Password") },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
    )
    Text("Steam may ask for a Steam Guard code next. The password is sent to Steam and not kept.")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button({ onSubmit(name, password) }, enabled = name.isNotBlank() && password.isNotEmpty()) { Text("Sign in") }
        TextButton(onBack) { Text("Back") }
    }
}

@Composable
private fun GuardPrompt(
    state: LoginState.NeedsGuard,
    onSubmit: (String) -> Unit,
    onCancel: () -> Unit,
) {
    var code by remember { mutableStateOf("") }
    val what =
        when (state.request.kind) {
            GuardKind.EMAIL_CODE -> "the code Steam emailed you"
            GuardKind.DEVICE_CODE -> "the code from the Steam mobile app"
            GuardKind.DEVICE_CONFIRMATION -> "no code"
        }
    if (state.request.rejectedBefore) Text("That code was not accepted.", color = MaterialTheme.colorScheme.error)
    Text("Enter $what.")
    OutlinedTextField(code, { code = it }, label = { Text("Steam Guard code") }, singleLine = true)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button({ onSubmit(code) }, enabled = code.isNotBlank()) { Text("Submit") }
        TextButton(onCancel) { Text("Cancel") }
    }
}

private fun failureText(reason: SteamAuthFailure): String =
    when (reason) {
        SteamAuthFailure.BAD_CREDENTIALS -> "Steam did not accept the account name or password."
        SteamAuthFailure.GUARD_REJECTED -> "The Steam Guard check did not pass."
        SteamAuthFailure.QR_DENIED -> "The sign-in was declined in the Steam mobile app."
        SteamAuthFailure.TIMED_OUT -> "The sign-in took too long. Try again."
        SteamAuthFailure.RATE_LIMITED -> "Steam asked Tether to slow down. Wait a while before trying again."
        SteamAuthFailure.UNAVAILABLE -> "Steam could not be reached, or Steam sign-in is not available in this build."
    }

private const val QR_DP = 240
