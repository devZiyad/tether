// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.ui.registry

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.devziyad.tether.core.registry.RegistryState
import io.github.devziyad.tether.core.registry.UpdateResult
import io.github.devziyad.tether.data.AppSettings
import io.github.devziyad.tether.data.RegistryManager
import io.github.devziyad.tether.scan.ScanOrchestrator
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class RegistryViewModel
    @Inject
    constructor(
        private val registry: RegistryManager,
        private val settings: AppSettings,
        private val scanner: ScanOrchestrator,
    ) : ViewModel() {
        val state: StateFlow<RegistryState?> = registry.state

        val url: StateFlow<String> =
            settings.registryUrl.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), "")

        private val _result = MutableStateFlow<String?>(null)
        val result: StateFlow<String?> = _result.asStateFlow()

        private val _updating = MutableStateFlow(false)
        val updating: StateFlow<Boolean> = _updating.asStateFlow()

        init {
            viewModelScope.launch { registry.current() }
        }

        fun saveUrl(value: String) {
            viewModelScope.launch { settings.setRegistryUrl(value) }
        }

        /** Downloads the registry from [url]; on success the library is rescanned so new profiles apply. */
        fun update(url: String) {
            if (_updating.value) return
            _updating.value = true
            viewModelScope.launch {
                try {
                    settings.setRegistryUrl(url)
                    _result.value =
                        when (val r = registry.update(url.trim())) {
                            is UpdateResult.Updated -> {
                                scanner.scanAll()
                                "Updated to version ${r.version}."
                            }
                            UpdateResult.AlreadyUpToDate -> "Already up to date."
                            is UpdateResult.Failed -> "Update failed: ${r.reason}. The previous registry stays in use."
                        }
                } finally {
                    _updating.value = false
                }
            }
        }

        private companion object {
            const val STOP_TIMEOUT_MS = 5_000L
        }
    }
