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
import io.github.devziyad.tether.MainActivity
import io.github.devziyad.tether.R

/**
 * Tells the user, when a runner opens, that the server has a newer save than this device. Tether never syncs while the
 * runner is open (ADR 0006), so the message says what to do; it changes nothing by itself. Silent if notifications
 * are not allowed (the same fact is in the sync log).
 */
class NewerSaveNotifier(
    private val context: Context,
    private val retry: () -> Unit,
) : SessionEffects {
    override fun retryWhenOnline() = retry()

    override fun newerSaveOnServer(
        runnerId: String,
        gameNames: List<String>,
    ) {
        val allowed =
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        if (gameNames.isEmpty() || !allowed) return
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Newer save available", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Shown when a game app opens while your server has a newer save."
            },
        )
        val open =
            PendingIntent.getActivity(
                context,
                0,
                Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        val names = gameNames.joinToString()
        val notification =
            NotificationCompat
                .Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("Newer save on your server")
                .setContentText(
                    "$names: close the game app and sync in Tether before playing, or you may lose progress.",
                ).setStyle(
                    NotificationCompat.BigTextStyle().bigText(
                        "$names: your server has a newer save than this device. Close the game app, open Tether " +
                            "and tap Sync now (or start the game with Play in Tether next time).",
                    ),
                ).setContentIntent(open)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .build()
        NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification)
    }

    private companion object {
        const val CHANNEL_ID = "newer-save"
        const val NOTIFICATION_ID = 2
    }
}
