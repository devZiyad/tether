// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.backend.steam

import java.io.IOException

/**
 * One file in an app's Steam Cloud.
 *
 * @property root the path prefix Steam lists for the file, verbatim: the root token followed by the folder, as the PC
 * client wrote it (for example `%WinAppDataLocalLow%Team Cherry/Hollow Knight/`, from a real read-only session,
 * ADR 0007 section 4). Tether never translates roots or tokens.
 * @property path the file name relative to [root], `/`-separated (for example `user1.dat`).
 * @property sha1 lower-case hex SHA-1 as Steam reports it. Used only to tell whether two copies are equal, never for
 * security: snapshots are hashed with SHA-256.
 * @property platforms Steam's per-file platform bitmask (`ERemoteStoragePlatform`: Windows 1, OSX 2, Linux 8,
 * Android 32, all -1). It decides which machines download the file, not the platform that uploaded it.
 */
public data class CloudFile(
    val root: String,
    val path: String,
    val sha1: String,
    val size: Long,
    val timestamp: Long,
    val platforms: Int,
)

/**
 * What Steam says an app's cloud holds.
 *
 * @property changeNumber moves whenever any machine changes the app's cloud.
 * @property complete false if the list could not be read to the end. An incomplete list is never used to decide.
 */
public data class CloudListing(
    val changeNumber: Long,
    val files: List<CloudFile>,
    val complete: Boolean = true,
)

/** A file to put in the cloud. [platforms] null means "let the adapter use its default" (ADR 0007, V3). */
public class CloudUpload(
    public val root: String,
    public val path: String,
    public val bytes: ByteArray,
    public val platforms: Int?,
)

/** A file to remove from the cloud. */
public data class CloudRemoval(
    val root: String,
    val path: String,
)

/** Everything one push changes. Steam applies it as one batch, so a cut connection leaves the cloud as it was. */
public class CloudBatch(
    public val uploads: List<CloudUpload>,
    public val removals: List<CloudRemoval>,
)

/** Steam could not be used right now: the network, a refused logon, a server error. Retry later. */
public open class SteamUnavailableException(
    message: String,
    cause: Throwable? = null,
) : IOException(message, cause)

/**
 * Steam refused the saved sign-in (`AccessDenied`, `Expired`, `InvalidPassword`) although the token has not expired by
 * its own dates. The token may be renewed; if that does not help, the user has to sign in again.
 */
public class SteamLogonRefusedException(
    message: String,
) : SteamUnavailableException(message)

/** Steam is throttling this account or address (`RateLimitExceeded`, `AccountLoginDeniedThrottle`). Back off. */
public class SteamThrottledException(
    message: String,
    cause: Throwable? = null,
) : SteamUnavailableException(message, cause)

/** Another client took the session (`LoggedInElsewhere`). Never answer by reconnecting in a loop. */
public class SteamSessionTakenException(
    message: String,
    cause: Throwable? = null,
) : SteamUnavailableException(message, cause)

/**
 * The only seam between Tether's Steam sync and a Steam client library (ADR 0007). The JavaSteam adapter implements
 * it; every test uses a fake. Methods connect, log on and off by themselves where needed: callers never hold a
 * connection. Failures are [SteamUnavailableException] (an [IOException]).
 */
public interface SteamCloudPort {
    /** The files of [appId]'s cloud and its change number. */
    public suspend fun list(appId: Long): CloudListing

    /** The content of [file]. Saves are small, so it is returned whole. */
    public suspend fun download(
        appId: Long,
        file: CloudFile,
    ): ByteArray

    /**
     * True if another machine reports an unfinished sync or upload for [appId]. Nothing is written then. The JavaSteam
     * adapter does not ask Steam and always answers false.
     */
    public suspend fun hasPendingRemoteOperations(appId: Long): Boolean

    /** Applies [batch] as one unit and returns the app's new change number. Throws if any part fails. */
    public suspend fun apply(
        appId: Long,
        batch: CloudBatch,
    ): Long
}
