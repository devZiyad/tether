// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.backend.steam

import `in`.dragonbra.javasteam.enums.EResult
import `in`.dragonbra.javasteam.rpc.service.Authentication
import `in`.dragonbra.javasteam.steam.handlers.steamapps.SteamApps
import `in`.dragonbra.javasteam.steam.handlers.steamcloud.SteamCloud
import `in`.dragonbra.javasteam.steam.handlers.steamunifiedmessages.SteamUnifiedMessages
import `in`.dragonbra.javasteam.steam.handlers.steamuser.LogOnDetails
import `in`.dragonbra.javasteam.steam.handlers.steamuser.SteamUser
import `in`.dragonbra.javasteam.steam.handlers.steamuser.callback.LoggedOnCallback
import `in`.dragonbra.javasteam.steam.steamclient.SteamClient
import `in`.dragonbra.javasteam.steam.steamclient.callbackmgr.CallbackManager
import `in`.dragonbra.javasteam.steam.steamclient.callbacks.ConnectedCallback
import `in`.dragonbra.javasteam.steam.steamclient.callbacks.DisconnectedCallback
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.Closeable
import java.util.concurrent.CompletableFuture
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** The `loginID` Tether logs on with, so it never collides with another JavaSteam session behind the same router. */
internal const val TETHER_LOGIN_ID: Int = 0x54455448 // "TETH"

internal const val CONNECT_TIMEOUT_MS: Long = 20_000L
internal const val LOGON_TIMEOUT_MS: Long = 30_000L
private const val PUMP_WAIT_MS: Long = 250L

/** Waits for a Java future without blocking a thread. */
internal suspend fun <T> CompletableFuture<T>.awaitFuture(): T =
    suspendCancellableCoroutine { cont ->
        whenComplete { value, error ->
            when {
                error != null -> cont.resumeWithException(error.cause ?: error)
                else -> cont.resume(value)
            }
        }
        cont.invokeOnCancellation { cancel(false) }
    }

/**
 * One connection to Steam for one piece of work: connect, log on, work, log off (ADR 0007, decision 5). It owns the
 * `SteamClient`, runs its callback pump on a background coroutine, and is always closed by the caller.
 *
 * The adapter is written from JavaSteam's API and the read-only session of ADR 0007. The parts that session did not
 * exercise (marked "unverified" where they are used) are not proven against Steam.
 */
internal class SteamLink : Closeable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val client = SteamClient()
    val manager = CallbackManager(client)
    val user: SteamUser = checkNotNull(client.getHandler(SteamUser::class.java))
    val apps: SteamApps = checkNotNull(client.getHandler(SteamApps::class.java))
    val cloud: SteamCloud = checkNotNull(client.getHandler(SteamCloud::class.java))
    private var pump: Job? = null

    /** Steam's `Authentication` service on this connection (token list and revoke, V7). Needs a logged-on link. */
    val authenticationService: Authentication
        get() =
            checkNotNull(client.getHandler(SteamUnifiedMessages::class.java)) { "no unified messages handler" }
                .createService(Authentication::class.java)

    /** Becomes true while Steam is disconnected; the QR login uses it to reconnect (Steam drops idle sessions). */
    @Volatile var dropped: Boolean = false
        private set

    private val subscriptions = mutableListOf<Closeable>()

    /** Connects and starts the callback pump. Throws [SteamUnavailableException] if Steam cannot be reached. */
    suspend fun connect() {
        val connected = CompletableDeferred<Unit>()
        subscriptions += manager.subscribe(ConnectedCallback::class.java) { connected.complete(Unit) }
        subscriptions +=
            manager.subscribe(DisconnectedCallback::class.java) {
                dropped = true
                connected.completeExceptionally(SteamUnavailableException("Could not connect to Steam"))
            }
        startPump()
        dropped = false
        connectOffMainThread()
        awaitOrUnavailable(CONNECT_TIMEOUT_MS, "Steam did not answer in time") { connected.await() }
    }

    /** Connects again after Steam dropped the connection, on the same client. */
    suspend fun reconnect() {
        val connected = CompletableDeferred<Unit>()
        val sub = manager.subscribe(ConnectedCallback::class.java) { connected.complete(Unit) }
        try {
            dropped = false
            connectOffMainThread()
            awaitOrUnavailable(CONNECT_TIMEOUT_MS, "Steam did not answer in time") { connected.await() }
        } finally {
            sub.close()
        }
    }

    /**
     * JavaSteam looks up Steam's server list on the calling thread, which Android refuses on the main thread
     * (`NetworkOnMainThreadException`, found on a real phone), so the call is always made from the IO dispatcher.
     */
    private suspend fun connectOffMainThread() = withContext(Dispatchers.IO) { client.connect() }

    /**
     * Logs on with a refresh token. Maps Steam's refusals to the exceptions the sync layer understands. If Steam
     * refuses the saved sign-in and [renewer] is given, the token is renewed once and the logon tried once more; if
     * that fails too the first refusal is thrown (and the user signs in again).
     */
    suspend fun logOn(
        session: SteamSession,
        renewer: SessionRenewer? = null,
    ): SteamSession {
        try {
            attemptLogOn(session)
            return session
        } catch (refused: SteamLogonRefusedException) {
            val fresh = renewer?.renew(session) { renewedToken(it) } ?: throw refused
            SteamDiagnostics.note("logon refused; trying once more with a renewed token")
            if (dropped) reconnect()
            try {
                attemptLogOn(fresh)
                return fresh
            } catch (again: SteamLogonRefusedException) {
                again.addSuppressed(refused)
                throw again
            }
        }
    }

    private suspend fun attemptLogOn(session: SteamSession) {
        val result = CompletableDeferred<LoggedOnCallback>()
        val sub = manager.subscribe(LoggedOnCallback::class.java) { result.complete(it) }
        SteamDiagnostics.note("logon with a token: ${TokenClaims.describe(session.refreshToken)}")
        try {
            user.logOn(
                LogOnDetails(
                    username = session.accountName,
                    accessToken = session.refreshToken,
                    loginID = TETHER_LOGIN_ID,
                    // The real client logs on with this set; with false, saved sign-ins were refused after a while.
                    shouldRememberPassword = true,
                ),
            )
            val answer = awaitOrUnavailable(LOGON_TIMEOUT_MS, "Steam did not answer the logon") { result.await() }
            throwUnlessOk(answer.result)
        } finally {
            sub.close()
        }
    }

    private suspend fun <T> awaitOrUnavailable(
        timeoutMs: Long,
        message: String,
        block: suspend () -> T,
    ): T =
        try {
            withTimeout(timeoutMs) { block() }
        } catch (e: TimeoutCancellationException) {
            throw SteamUnavailableException(message, e)
        }

    private fun startPump() {
        if (pump != null) return
        pump =
            scope.launch {
                while (isActive) manager.runWaitCallbacks(PUMP_WAIT_MS)
            }
    }

    /** Subscribes to a callback for as long as this link lives. */
    inline fun <reified T : `in`.dragonbra.javasteam.steam.steamclient.callbackmgr.CallbackMsg> listen(
        crossinline action: (T) -> Unit,
    ) {
        track(manager.subscribe(T::class.java) { action(it) })
    }

    fun track(subscription: Closeable) {
        subscriptions += subscription
    }

    /** Logs off if logged on and always disconnects and stops the pump. Safe to call twice. */
    override fun close() {
        subscriptions.forEach { closeQuietly(it) }
        subscriptions.clear()
        // Logging off and disconnecting write to the socket, which Android refuses on the main thread, so the cleanup
        // runs on the IO dispatcher (a scope of its own: [scope] is cancelled only when the cleanup is over).
        cleanup =
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    if (client.isConnected) user.logOff()
                } finally {
                    client.disconnect()
                    scope.cancel()
                }
            }
    }

    private var cleanup: Job? = null

    /**
     * [close], then wait until the log-off and disconnect are really over. Callers use this so the next logon never
     * starts while this one is still ending: Steam refuses a second logon with the same login id (`AccessDenied`,
     * seen on a real phone when two reads followed each other).
     */
    suspend fun finish() {
        close()
        withContext(NonCancellable) { cleanup?.join() }
    }

    // Closing is cleanup: a failure to unsubscribe must not hide the real outcome of the work.
    @Suppress("SwallowedException")
    private fun closeQuietly(subscription: Closeable) {
        try {
            subscription.close()
        } catch (e: java.io.IOException) {
            return
        }
    }

    private fun throwUnlessOk(result: EResult) {
        refusal(result)?.let { throw it }
    }

    private fun refusal(result: EResult): SteamUnavailableException? =
        when (result) {
            EResult.OK -> null
            EResult.RateLimitExceeded, EResult.AccountLoginDeniedThrottle ->
                SteamThrottledException("Steam asked Tether to slow down ($result)")
            EResult.LoggedInElsewhere -> SteamSessionTakenException("The account is logged on elsewhere")
            EResult.AccessDenied, EResult.Expired, EResult.InvalidPassword ->
                SteamLogonRefusedException("Steam refused the saved sign-in ($result)")
            else -> SteamUnavailableException("Steam refused the logon ($result)")
        }
}
