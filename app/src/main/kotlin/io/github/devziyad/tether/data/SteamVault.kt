// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import io.github.devziyad.tether.backend.steam.SteamPause
import io.github.devziyad.tether.backend.steam.SteamPauseReason
import io.github.devziyad.tether.backend.steam.SteamPauseStore
import io.github.devziyad.tether.backend.steam.SteamSession
import io.github.devziyad.tether.backend.steam.SteamTokenVault
import io.github.devziyad.tether.core.data.dao.SteamDao
import io.github.devziyad.tether.core.data.entity.SteamAccountEntity
import io.github.devziyad.tether.core.sync.SecretCipher
import io.github.devziyad.tether.core.sync.SecretCipherException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.steamStore by preferencesDataStore(name = "steam_vault")

/**
 * Keeps the Steam session: the refresh token, the account name and the auth client id are stored only as AES-GCM
 * tokens ([SecretCipher], Android Keystore key). No password is ever stored (ADR 0007). The account row in Room
 * (name and id, no secrets) is kept in step so screens can show who is signed in.
 */
class SteamVault(
    private val context: Context,
    private val cipher: SecretCipher,
    private val dao: SteamDao,
    private val now: () -> Long = System::currentTimeMillis,
) : SteamTokenVault,
    SteamPauseStore {
    private val tokenKey = stringPreferencesKey("session_enc")
    private val ackKey = booleanPreferencesKey("disclosure_accepted")

    private val pauseReasonKey = stringPreferencesKey("pause_reason")
    private val pauseUntilKey = longPreferencesKey("pause_until")

    /** Not a secret, and not tied to the account: signing out ([clear]) does not end it. */
    override val pause: Flow<SteamPause?> =
        context.steamStore.data.map { stored ->
            val reason = SteamPauseReason.entries.firstOrNull { it.name == stored[pauseReasonKey] }
            val until = stored[pauseUntilKey]
            if (reason != null && until != null) SteamPause(reason, until) else null
        }

    override suspend fun savePause(pause: SteamPause) {
        context.steamStore.edit {
            it[pauseReasonKey] = pause.reason.name
            it[pauseUntilKey] = pause.untilMillis
        }
    }

    override suspend fun save(session: SteamSession) {
        val text =
            listOf(
                session.accountName,
                session.steamId,
                session.clientId,
                session.refreshToken,
            ).joinToString("\n")
        context.steamStore.edit { it[tokenKey] = cipher.encrypt(text, CONTEXT) }
        dao.clearAccount()
        dao.putAccount(SteamAccountEntity(session.steamId, session.accountName, now()))
    }

    /** The saved session, or null if there is none or it cannot be read (for example the Keystore key was lost). */
    override suspend fun load(): SteamSession? {
        val token =
            context.steamStore.data
                .first()[tokenKey]
                ?.takeIf { it.isNotEmpty() } ?: return null
        return try {
            parse(cipher.decrypt(token, CONTEXT))
        } catch (
            @Suppress("SwallowedException") e: SecretCipherException, // unreadable means "signed out", never a crash
        ) {
            null
        }
    }

    override suspend fun clear() {
        context.steamStore.edit { it.remove(tokenKey) }
        dao.clearAccount()
    }

    /** Whether the user has read and accepted the unofficial-client disclosure (asked before the first login). */
    val disclosureAccepted: Flow<Boolean> = context.steamStore.data.map { it[ackKey] == true }

    suspend fun acceptDisclosure() {
        context.steamStore.edit { it[ackKey] = true }
    }

    /** The stored text is `account \n steamId \n clientId \n token`; anything else is treated as no session. */
    private fun parse(text: String): SteamSession? {
        val parts = text.split("\n", limit = PARTS)
        val ids = parts.drop(1).take(2).map { it.toLongOrNull() }
        val token = parts.getOrNull(PARTS - 1).orEmpty()
        return if (parts.size == PARTS && ids.all { it != null } && token.isNotEmpty()) {
            SteamSession(parts[0], ids[0] ?: 0L, token, ids[1] ?: 0L)
        } else {
            null
        }
    }

    private companion object {
        const val CONTEXT = "steam.session"
        const val PARTS = 4
    }
}
