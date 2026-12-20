// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.ui.sync

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.devziyad.tether.data.AppSettings
import io.github.devziyad.tether.session.SessionService
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SessionSettingsViewModel
    @Inject
    constructor(
        private val settings: AppSettings,
        @ApplicationContext private val context: Context,
    ) : ViewModel() {
        val enabled: StateFlow<Boolean> =
            settings.sessionDetection.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), false)

        fun setEnabled(on: Boolean) {
            viewModelScope.launch {
                settings.setSessionDetection(on)
                SessionService.reconcile(context, on)
            }
        }

        /** Called when the user comes back from the system settings screen. */
        fun refresh() {
            SessionService.reconcile(context, enabled.value)
        }

        private companion object {
            const val STOP_TIMEOUT_MS = 5_000L
        }
    }
