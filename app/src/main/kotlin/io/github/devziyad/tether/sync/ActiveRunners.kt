// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.sync

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** The runners whose app is in a play session right now, as reported by session detection (ADR 0006). */
class ActiveRunners {
    private val _running = MutableStateFlow<Set<String>>(emptySet())
    val running: StateFlow<Set<String>> = _running.asStateFlow()

    fun started(runnerId: String) = _running.update { it + runnerId }

    fun ended(runnerId: String) = _running.update { it - runnerId }

    fun contains(runnerId: String) = runnerId in _running.value
}
