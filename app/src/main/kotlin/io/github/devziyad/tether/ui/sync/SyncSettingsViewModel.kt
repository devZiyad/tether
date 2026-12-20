// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.ui.sync

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.devziyad.tether.backend.webdav.ServerUrlCheck
import io.github.devziyad.tether.backend.webdav.ServerUrlPolicy
import io.github.devziyad.tether.core.data.TetherDatabase
import io.github.devziyad.tether.core.data.entity.DeviceEntity
import io.github.devziyad.tether.core.sync.Backend
import io.github.devziyad.tether.core.sync.ServerTestResult
import io.github.devziyad.tether.core.sync.ServerTester
import io.github.devziyad.tether.data.BackendFactory
import io.github.devziyad.tether.data.DeviceId
import io.github.devziyad.tether.data.SyncConfig
import io.github.devziyad.tether.data.SyncSettingsStore
import io.github.devziyad.tether.data.SyncSettingsView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.IOException
import javax.inject.Inject

/** What the form currently contains. [password] is blank to keep the saved one. */
data class SyncForm(
    val url: String,
    val user: String,
    val password: String,
    val deviceName: String,
)

@HiltViewModel
class SyncSettingsViewModel
    @Inject
    constructor(
        private val store: SyncSettingsStore,
        private val factory: BackendFactory,
        private val db: TetherDatabase,
        @ApplicationContext private val context: Context,
    ) : ViewModel() {
        val settings: StateFlow<SyncSettingsView?> =
            store.view.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), null)

        val devices: StateFlow<List<DeviceEntity>> =
            db.deviceDao().observeAll().stateIn(
                viewModelScope,
                SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
                emptyList(),
            )

        private val _busy = MutableStateFlow(false)
        val busy: StateFlow<Boolean> = _busy.asStateFlow()

        private val _testResult = MutableStateFlow<ServerTestResult?>(null)
        val testResult: StateFlow<ServerTestResult?> = _testResult.asStateFlow()

        private val _message = MutableStateFlow<String?>(null)
        val message: StateFlow<String?> = _message.asStateFlow()

        fun dismissMessage() {
            _message.value = null
        }

        /** Returns a message for the address field if [url] is not acceptable, or null if it is. */
        fun checkUrl(url: String): String? = (ServerUrlPolicy.check(url) as? ServerUrlCheck.Rejected)?.reason

        /** Saves the form if it is valid; returns what is wrong, or null on success. */
        suspend fun save(form: SyncForm): String? {
            val problem = validate(form, hasSavedPassword = settings.value?.hasPassword == true)
            if (problem == null) {
                val url = (ServerUrlPolicy.check(form.url) as ServerUrlCheck.Ok).url.toString()
                store.save(url, form.user.trim(), form.password.ifEmpty { null }, form.deviceName.trim())
                _message.value = "Saved."
            }
            return problem
        }

        private fun validate(
            form: SyncForm,
            hasSavedPassword: Boolean,
        ): String? =
            checkUrl(form.url)
                ?: "Enter the user name.".takeIf { form.user.isBlank() }
                ?: "Enter the password.".takeIf { form.password.isEmpty() && !hasSavedPassword }
                ?: "Give this device a name.".takeIf { form.deviceName.isBlank() || form.deviceName.length > MAX_NAME }

        /** Runs "Test server" with what is typed (nothing needs to be saved first). */
        fun test(form: SyncForm) {
            runBusy {
                val config = configFor(form) ?: return@runBusy
                _testResult.value = null
                val backend = factory.create(config)
                val result = ServerTester().test(backend, config.deviceName)
                _testResult.value = result
                if (result.ok) refreshDevices(backend)
            }
        }

        /** Marks [deviceId] as retired on the server (its history stays) and refreshes the device list. */
        fun retire(deviceId: String) {
            runBusy {
                val config = store.load()
                if (config == null) {
                    _message.value = "Save the server settings first."
                    return@runBusy
                }
                val backend = factory.create(config)
                backend.retire(deviceId)
                refreshDevices(backend)
                _message.value = "Device retired. Its saved history stays on the server."
            }
        }

        /** Forgets the server and the credentials on this device; the server and other devices are not touched. */
        fun signOut() {
            viewModelScope.launch {
                store.clear()
                db.deviceDao().deleteAllExcept(emptyList())
                _testResult.value = null
                _message.value = "Signed out. Your synced data on the server was not touched."
            }
        }

        private suspend fun configFor(form: SyncForm): SyncConfig? {
            val saved = store.load()
            val problem = validate(form, hasSavedPassword = saved != null)
            if (problem != null) {
                _message.value = problem
                return null
            }
            val password = form.password.ifEmpty { saved?.password }.orEmpty()
            return SyncConfig(
                form.url.trim(),
                form.user.trim(),
                password,
                DeviceId.get(context),
                form.deviceName.trim(),
            )
        }

        private suspend fun refreshDevices(backend: Backend) {
            val retired = backend.listRetired()
            val rows =
                backend.listDevices().map {
                    DeviceEntity(
                        it.deviceId,
                        it.name,
                        it.lastSeen,
                        it.deviceId in retired,
                        it.deviceId == backend.deviceId,
                    )
                }
            db.deviceDao().upsertAll(rows)
            db.deviceDao().deleteAllExcept(rows.map { it.deviceId })
        }

        /** Runs [block] with the busy flag; failures become a short message (never a stack trace or an address). */
        private fun runBusy(block: suspend () -> Unit) {
            if (_busy.value) return
            _busy.value = true
            viewModelScope.launch {
                try {
                    block()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: IOException) {
                    _message.value = e.message ?: "Could not reach the server."
                } catch (e: IllegalArgumentException) {
                    _message.value = e.message ?: "That address is not allowed."
                } finally {
                    _busy.value = false
                }
            }
        }

        private companion object {
            const val STOP_TIMEOUT_MS = 5_000L
            const val MAX_NAME = 40
        }
    }
