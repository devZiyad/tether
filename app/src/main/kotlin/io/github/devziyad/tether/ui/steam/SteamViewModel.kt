// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.ui.steam

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.devziyad.tether.backend.steam.LoginState
import io.github.devziyad.tether.backend.steam.QrMatrix
import io.github.devziyad.tether.backend.steam.SteamLoginController
import io.github.devziyad.tether.backend.steam.SteamPause
import io.github.devziyad.tether.backend.steam.SteamServices
import io.github.devziyad.tether.backend.steam.whileItLasts
import io.github.devziyad.tether.data.SteamVault
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** The Steam account screen: the disclosure, QR or password login, Steam Guard and sign-out (ADR 0007). */
@HiltViewModel
class SteamViewModel
    @Inject
    constructor(
        services: SteamServices,
        private val vault: SteamVault,
    ) : ViewModel() {
        private val controller = SteamLoginController(services.auth, vault, viewModelScope)

        val state: StateFlow<LoginState> = controller.state

        /** The QR code to show while the state is [LoginState.ShowingQr]; redrawn whenever Steam refreshes it. */
        val qr: StateFlow<QrMatrix?> =
            controller.state
                .map { (it as? LoginState.ShowingQr)?.let { s -> QrMatrix.encode(s.url) } }
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), null)

        val disclosureAccepted: StateFlow<Boolean> =
            vault.disclosureAccepted.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), false)

        /** Why Tether does not use Steam right now and until when, or null. */
        val pause: StateFlow<SteamPause?> =
            vault.pause.whileItLasts().stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), null)

        init {
            viewModelScope.launch { controller.restore() }
        }

        fun acceptDisclosure() {
            viewModelScope.launch { vault.acceptDisclosure() }
        }

        fun startQr() = controller.startQr()

        fun startPassword(
            accountName: String,
            password: String,
        ) = controller.startPassword(accountName.trim(), password)

        fun submitCode(code: String) = controller.submitGuardCode(code.trim())

        fun cancel() = controller.cancel()

        fun signOut() = controller.signOut()

        private companion object {
            const val STOP_TIMEOUT_MS = 5_000L
        }
    }
