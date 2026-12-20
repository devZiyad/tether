// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import io.github.devziyad.tether.core.sync.SecretCipher
import io.github.devziyad.tether.core.sync.SecretCipherException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

private val Context.syncStore by preferencesDataStore(name = "sync_settings")

/** The AES key that protects the sync credentials. It lives in the Android Keystore and cannot be exported. */
object KeystoreKey {
    private const val PROVIDER = "AndroidKeyStore"
    private const val ALIAS = "tether_sync_v1"
    private const val KEY_BITS = 256

    @Synchronized
    fun get(): SecretKey {
        val store = KeyStore.getInstance(PROVIDER).apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val spec =
            KeyGenParameterSpec
                .Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(KEY_BITS)
                .build()
        return KeyGenerator
            .getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
            .apply { init(spec) }
            .generateKey()
    }
}

/**
 * Everything needed to talk to the sync server. [toString] hides the credentials so a stray log line or crash report
 * cannot leak them.
 */
data class SyncConfig(
    val url: String,
    val user: String,
    val password: String,
    val deviceId: String,
    val deviceName: String,
) {
    override fun toString() = "SyncConfig(deviceId=$deviceId)"
}

/** What the Settings screen may show. The password is never part of it. */
data class SyncSettingsView(
    val url: String,
    val user: String,
    val hasPassword: Boolean,
    val deviceName: String,
    /** The saved credentials exist but cannot be decrypted (for example the Keystore key was lost). */
    val credentialsUnreadable: Boolean,
)

/**
 * Sync settings in DataStore. The user name and password are stored only as AES-GCM tokens from [SecretCipher]; the
 * address and the device name are not secret.
 */
class SyncSettingsStore(
    private val context: Context,
    private val cipher: SecretCipher,
    private val deviceId: () -> String,
) {
    private val urlKey = stringPreferencesKey("url")
    private val userKey = stringPreferencesKey("user_enc")
    private val passwordKey = stringPreferencesKey("password_enc")
    private val nameKey = stringPreferencesKey("device_name")

    val view: Flow<SyncSettingsView> =
        context.syncStore.data.map { p ->
            val readable = readable(p[userKey], p[passwordKey])
            SyncSettingsView(
                url = p[urlKey].orEmpty(),
                user =
                    p[userKey]
                        ?.takeIf { readable && it.isNotEmpty() }
                        ?.let {
                            cipher.decrypt(
                                it,
                                USER_CONTEXT,
                            )
                        }.orEmpty(),
                hasPassword = readable && !p[passwordKey].isNullOrEmpty(),
                deviceName = p[nameKey] ?: defaultDeviceName(),
                credentialsUnreadable = !readable,
            )
        }

    /** True if both tokens are empty (nothing saved yet) or decrypt fine. */
    private fun readable(
        user: String?,
        password: String?,
    ): Boolean =
        try {
            user?.takeIf { it.isNotEmpty() }?.let { cipher.decrypt(it, USER_CONTEXT) }
            password?.takeIf { it.isNotEmpty() }?.let { cipher.decrypt(it, PASSWORD_CONTEXT) }
            true
        } catch (
            @Suppress("SwallowedException") e: SecretCipherException, // reported as credentialsUnreadable
        ) {
            false
        }

    /** The full configuration, or null if no server is saved or the saved credentials cannot be read. */
    suspend fun load(): SyncConfig? {
        val p = context.syncStore.data.first()
        val parts = listOf(p[urlKey], p[userKey], p[passwordKey])
        if (parts.any { it.isNullOrEmpty() }) return null
        return try {
            SyncConfig(
                url = p[urlKey].orEmpty(),
                user = cipher.decrypt(p[userKey].orEmpty(), USER_CONTEXT),
                password = cipher.decrypt(p[passwordKey].orEmpty(), PASSWORD_CONTEXT),
                deviceId = deviceId(),
                deviceName = p[nameKey] ?: defaultDeviceName(),
            )
        } catch (
            @Suppress("SwallowedException") e: SecretCipherException, // shown as credentialsUnreadable
        ) {
            null
        }
    }

    /** Saves the form. A null [password] keeps the saved one, so the address can change without retyping it. */
    suspend fun save(
        url: String,
        user: String,
        password: String?,
        deviceName: String,
    ) {
        context.syncStore.edit {
            it[urlKey] = url
            it[userKey] = cipher.encrypt(user, USER_CONTEXT)
            if (password != null) it[passwordKey] = cipher.encrypt(password, PASSWORD_CONTEXT)
            it[nameKey] = deviceName
        }
    }

    /** Forgets the server and the credentials on this device. Nothing on the server is touched. */
    suspend fun clear() {
        context.syncStore.edit {
            it.remove(urlKey)
            it.remove(userKey)
            it.remove(passwordKey)
        }
    }

    private fun defaultDeviceName(): String =
        android.os.Build.MODEL
            .orEmpty()
            .ifBlank { "This device" }

    private companion object {
        const val USER_CONTEXT = "webdav.user"
        const val PASSWORD_CONTEXT = "webdav.password"
    }
}
