// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.backend.steam

import java.io.IOException

/**
 * A signed-in Steam session. Only the refresh token is stored (ADR 0007); the password is never kept. [toString]
 * hides the token so a stray log line or crash report cannot leak it.
 */
public class SteamSession(
    public val accountName: String,
    public val steamId: Long,
    public val refreshToken: String,
    /**
     * The id of the auth session that issued the token (`AuthSession.clientID`). JavaSteam's upload call takes it
     * (ADR 0007, V4), so it is kept with the token. 0 means unknown.
     */
    public val clientId: Long = 0L,
) {
    override fun toString(): String = "SteamSession(account=<hidden>)"
}

/** What Steam Guard asks for. */
public enum class GuardKind {
    /** A code Steam sent by email. */
    EMAIL_CODE,

    /** The code from the Steam mobile app's authenticator. */
    DEVICE_CODE,

    /** Approval in the Steam mobile app; no code to type. */
    DEVICE_CONFIRMATION,
}

/** @property rejectedBefore the previous code was wrong, so the user is asked again. */
public data class GuardRequest(
    val kind: GuardKind,
    val rejectedBefore: Boolean,
)

/** Why a login did not complete. */
public enum class SteamAuthFailure {
    BAD_CREDENTIALS,
    GUARD_REJECTED,
    QR_DENIED,
    TIMED_OUT,
    RATE_LIMITED,
    UNAVAILABLE,
}

public class SteamAuthException(
    public val reason: SteamAuthFailure,
    message: String? = null,
) : IOException(message ?: reason.name)

/**
 * Steam login and sign-out (ADR 0007). The JavaSteam adapter implements it; tests use a fake. Cancelling the calling
 * coroutine cancels the login. Implementations must reconnect and keep polling the same QR session when Steam drops
 * an unauthenticated connection (it does so after about 60 seconds).
 */
public interface SteamAuthPort {
    /**
     * Signs in by QR code: [onChallenge] gets the URL to show as a QR code, again whenever Steam refreshes it. Returns
     * when the user approves in the Steam mobile app.
     */
    public suspend fun signInWithQr(onChallenge: (String) -> Unit): SteamSession

    /**
     * Signs in with an account name and password (the fallback). [guard] is asked whenever Steam Guard needs a code
     * (again with [GuardRequest.rejectedBefore] if the code was wrong). It returns the code, or null if the user gave
     * up; the call then fails with [SteamAuthFailure.GUARD_REJECTED]. For [GuardKind.DEVICE_CONFIRMATION] the call is
     * only a notification: it returns at once, its result is ignored, and the port keeps polling for the approval.
     */
    public suspend fun signInWithPassword(
        accountName: String,
        password: String,
        guard: suspend (GuardRequest) -> String?,
    ): SteamSession

    /**
     * Tries to revoke the session's refresh token on Steam's side, so the device disappears from the account's device
     * list. Throws if it cannot (it cannot today, V7); the caller then tells the user to remove the device by hand.
     */
    public suspend fun revoke(session: SteamSession)
}

/** Where the signed-in session is kept between launches. The Android implementation encrypts the token. */
public interface SteamTokenVault {
    public suspend fun save(session: SteamSession)

    public suspend fun load(): SteamSession?

    public suspend fun clear()
}
