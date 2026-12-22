// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.sync

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import io.github.devziyad.tether.MainActivity
import io.github.devziyad.tether.R

/**
 * Tells the user that a newer save than the one on this device exists. Tether does not fetch it by itself (ADR 0008),
 * so the message says how to get it. There is at most one notification per game: a later one takes its place. Silent if
 * notifications are not allowed; the game page and the sync log say the same.
 */
class NewerSaveNotifier(
    private val context: Context,
) {
    fun show(
        gameId: String,
        name: String,
        gameIsOpen: Boolean,
    ) {
        val allowed =
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        if (!allowed) return
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Newer save available", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Shown when another device has a newer save of a game than this one."
            },
        )
        val open =
            PendingIntent.getActivity(
                context,
                0,
                Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        val text =
            if (gameIsOpen) {
                "Close the game before you play on, then start it with Play in Tether. Otherwise you continue from " +
                    "the older save on this device."
            } else {
                "Start the game with Play in Tether, or tap Sync now on its page, to get it. Nothing on this device " +
                    "was changed."
            }
        val notification =
            NotificationCompat
                .Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("Newer save of $name")
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(open)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .build()
        NotificationManagerCompat.from(context).notify(gameId, NOTIFICATION_ID, notification)
    }

    fun cancel(gameId: String) = NotificationManagerCompat.from(context).cancel(gameId, NOTIFICATION_ID)

    private companion object {
        const val CHANNEL_ID = "newer-save"
        const val NOTIFICATION_ID = 2
    }
}

/**
 * Remembers which newer saves the user was told about, across restarts, so that background sync says it once per save
 * and not every 30 minutes. A game can have one on each remote; its notification goes away when none is left.
 */
class WaitingSaves(
    context: Context,
    private val show: (gameId: String, name: String) -> Unit,
    private val cancel: (gameId: String) -> Unit,
) {
    private val told = context.getSharedPreferences("newer_saves", Context.MODE_PRIVATE)

    /** Tells the user, unless they were told about this very save. Returns whether it was new. */
    @Synchronized
    fun waiting(
        gameId: String,
        name: String,
        remote: String,
        headId: String,
    ): Boolean {
        val isNew = told.getString(key(gameId, remote), null) != headId
        if (isNew) {
            told.edit { putString(key(gameId, remote), headId) }
            show(gameId, name)
        }
        return isNew
    }

    /** The game is in sync with [remote] again. */
    @Synchronized
    fun settled(
        gameId: String,
        remote: String,
    ) {
        if (key(gameId, remote) !in told) return
        told.edit { remove(key(gameId, remote)) }
        if (told.all.keys.none { it.startsWith("$gameId\n") }) cancel(gameId)
    }

    private fun key(
        gameId: String,
        remote: String,
    ) = "$gameId\n$remote"
}
