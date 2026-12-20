// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.data

import io.github.devziyad.tether.core.registry.RegistryRepository
import io.github.devziyad.tether.core.registry.RegistryState
import io.github.devziyad.tether.core.registry.UpdateResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/** Holds the registry in effect (bundled or cached) and updates it from the network on request. */
class RegistryManager(
    private val repository: RegistryRepository,
) {
    private val _state = MutableStateFlow<RegistryState?>(null)
    val state: StateFlow<RegistryState?> = _state.asStateFlow()

    /** Loads the registry once; later calls return the current state. */
    suspend fun current(): RegistryState =
        _state.value ?: withContext(Dispatchers.IO) { repository.load() }.also { _state.value = it }

    suspend fun update(url: String): UpdateResult =
        withContext(Dispatchers.IO) {
            val result = repository.update(url)
            if (result is UpdateResult.Updated) _state.value = repository.load()
            result
        }
}
