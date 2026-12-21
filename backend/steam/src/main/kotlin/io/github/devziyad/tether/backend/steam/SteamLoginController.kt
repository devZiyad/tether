// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.backend.steam

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.IOException

/** What the login screen shows. No state ever carries a password or a token. */
public sealed interface LoginState {
    public data object Idle : LoginState

    /** Show [url] as a QR code for the Steam mobile app. Replaced when Steam refreshes it. */
    public data class ShowingQr(
        val url: String,
    ) : LoginState

    public data object Working : LoginState

    public data class NeedsGuard(
        val request: GuardRequest,
    ) : LoginState

    public data class SignedIn(
        val accountName: String,
    ) : LoginState

    public data class Failed(
        val reason: SteamAuthFailure,
        /** What went wrong, in the exception's words (never a token or an account name), for the screen to show. */
        val detail: String? = null,
    ) : LoginState

    /** Signed out. [revokeFailed]: the token could not be revoked on Steam's side; remove the device there by hand. */
    public data class SignedOut(
        val revokeFailed: Boolean,
    ) : LoginState
}

/**
 * The login flow as a state machine (task 3.6). It starts a QR or password login, relays Steam Guard prompts, keeps
 * the session in the [vault] and signs out (with a revoke attempt that does not work yet, V7). The password goes
 * straight to the port and is never held in a state.
 */
public class SteamLoginController(
    private val auth: SteamAuthPort,
    private val vault: SteamTokenVault,
    private val scope: CoroutineScope,
) {
    private val mutable = MutableStateFlow<LoginState>(LoginState.Idle)
    public val state: StateFlow<LoginState> = mutable

    private var job: Job? = null
    private var pendingCode: CompletableDeferred<String?>? = null

    /** Picks up a session saved earlier. */
    public suspend fun restore() {
        mutable.value = vault.load()?.let { LoginState.SignedIn(it.accountName) } ?: LoginState.Idle
    }

    public fun startQr() {
        begin { auth.signInWithQr { url -> mutable.value = LoginState.ShowingQr(url) } }
    }

    public fun startPassword(
        accountName: String,
        password: String,
    ) {
        begin { auth.signInWithPassword(accountName, password, ::askGuard) }
    }

    /** The code the user typed for the current [LoginState.NeedsGuard] prompt. */
    public fun submitGuardCode(code: String) {
        pendingCode?.complete(code)
    }

    /** Abandons a login in progress, including an open Steam Guard prompt. */
    public fun cancel() {
        pendingCode?.complete(null)
        job?.cancel()
        job = null
        if (mutable.value !is LoginState.SignedIn) mutable.value = LoginState.Idle
    }

    /**
     * Tries to revoke the token on Steam, then forgets it here. The local copy is removed whether or not the revoke
     * works, and today it does not (V7): the sign-in stays valid on Steam until the user removes the device there.
     */
    public fun signOut() {
        cancel()
        job =
            scope.launch {
                val session = vault.load()
                val revoked = session == null || runCatching { auth.revoke(session) }.isSuccess
                vault.clear()
                mutable.value = LoginState.SignedOut(revokeFailed = !revoked)
            }
    }

    private suspend fun askGuard(request: GuardRequest): String? {
        if (request.kind == GuardKind.DEVICE_CONFIRMATION) {
            // Approval happens in the Steam mobile app: there is no code to wait for, the port just keeps polling.
            mutable.value = LoginState.Working
            return ""
        }
        val answer = CompletableDeferred<String?>()
        pendingCode = answer
        mutable.value = LoginState.NeedsGuard(request)
        val code =
            try {
                answer.await()
            } finally {
                pendingCode = null
            }
        mutable.value = LoginState.Working // not reached when cancelled, so a cancel keeps the state it set
        return code
    }

    private fun begin(login: suspend () -> SteamSession) {
        cancel()
        mutable.value = LoginState.Working
        job =
            scope.launch {
                mutable.value =
                    try {
                        val session = login()
                        vault.save(session)
                        LoginState.SignedIn(session.accountName)
                    } catch (e: SteamAuthException) {
                        LoginState.Failed(e.reason, e.message?.takeIf { it != e.reason.name })
                    } catch (e: IOException) {
                        LoginState.Failed(SteamAuthFailure.UNAVAILABLE, "${e.javaClass.simpleName}: ${e.message}")
                    }
            }
    }
}
