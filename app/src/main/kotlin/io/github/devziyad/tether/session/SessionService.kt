// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.session

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dagger.hilt.android.AndroidEntryPoint
import io.github.devziyad.tether.MainActivity
import io.github.devziyad.tether.R
import io.github.devziyad.tether.core.data.TetherDatabase
import io.github.devziyad.tether.core.session.SessionListener
import io.github.devziyad.tether.core.session.SessionMonitor
import io.github.devziyad.tether.data.AppSettings
import io.github.devziyad.tether.data.RegistryManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Watches which registry runner is in the foreground and reports play sessions (ADR 0006).
 *
 * Foreground service type `specialUse`: Android 14 requires a type, and `dataSync` would be cut off after about six
 * hours a day on Android 15, in the middle of a long session. Polling happens only while the screen is on and backs
 * off while no runner is up ([SessionMonitor]), so the service is close to free when idle.
 */
@AndroidEntryPoint
class SessionService : Service() {
    @Inject lateinit var registry: RegistryManager

    @Inject lateinit var db: TetherDatabase

    @Inject lateinit var listener: SessionListener

    @Inject lateinit var settings: AppSettings

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val screenOn = MutableStateFlow(true)
    private var running = false

    private val screenReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(
                context: Context,
                intent: Intent,
            ) {
                screenOn.value = intent.action != Intent.ACTION_SCREEN_OFF
            }
        }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        // Must be promoted to the foreground at once, before anything slow.
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            notification(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
        )
        if (!UsageAccess.isGranted(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!running) {
            running = true
            screenOn.value = getSystemService(PowerManager::class.java).isInteractive
            val filter =
                IntentFilter().apply {
                    addAction(Intent.ACTION_SCREEN_ON)
                    addAction(Intent.ACTION_SCREEN_OFF)
                }
            ContextCompat.registerReceiver(this, screenReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            scope.launch { watch() }
        }
        return START_STICKY
    }

    private suspend fun watch() {
        val packages = packageToRunner()
        if (packages.isEmpty()) {
            // No runner in the registry has packages: nothing to watch. Stay quiet rather than poll for nothing.
            stopSelf()
            return
        }
        val monitor =
            SessionMonitor(
                source = UsageStatsSource(this, packages.keys),
                log = RoomSessionLog(db.playSessionDao()),
                listener = listener,
                packages = packages,
                clock = System::currentTimeMillis,
            )
        try {
            monitor.run(screenOn)
        } catch (e: CancellationException) {
            throw e
        } catch (
            @Suppress("SwallowedException") e: SecurityException, // usage access was revoked while running
        ) {
            settings.setSessionDetection(false)
            stopSelf()
        }
    }

    private suspend fun packageToRunner(): Map<String, String> =
        registry
            .current()
            .catalog.runners
            .flatMap { runner -> runner.profile.packages.map { it to runner.runnerId } }
            .toMap()

    private fun notification(): Notification {
        val channel =
            NotificationChannel(CHANNEL_ID, "Play session detection", NotificationManager.IMPORTANCE_MIN).apply {
                description = "Shown while Tether watches for game apps to sync saves around play sessions."
                setShowBadge(false)
            }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        val open =
            PendingIntent.getActivity(
                this,
                0,
                Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        return NotificationCompat
            .Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Tether is watching for play sessions")
            .setContentText("Saves sync when you open and close a game app.")
            .setContentIntent(open)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .build()
    }

    override fun onDestroy() {
        scope.cancel()
        if (running) runCatching { unregisterReceiver(screenReceiver) }
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "session-detection"
        private const val NOTIFICATION_ID = 1
        private const val SETTLE_MILLIS = 2_000L

        @Volatile private var lastStartAt = -SETTLE_MILLIS

        /** Starts detection. Does nothing (and does not crash) if the system refuses a start from the background. */
        fun start(context: Context) {
            try {
                lastStartAt = SystemClock.elapsedRealtime()
                ContextCompat.startForegroundService(context, Intent(context, SessionService::class.java))
            } catch (
                @Suppress("SwallowedException") e: IllegalStateException, // background start not allowed
            ) {
                // The next time the app is opened it starts the service again.
            }
        }

        /**
         * Stops detection. A stop that arrives before a just-requested start has reached `startForeground` crashes
         * the app ("did not then call startForeground"), so a stop within [SETTLE_MILLIS] of the last start waits.
         */
        fun stop(context: Context) {
            val app = context.applicationContext
            val wait = lastStartAt + SETTLE_MILLIS - SystemClock.elapsedRealtime()
            val stopNow = { app.stopService(Intent(app, SessionService::class.java)).let { } }
            if (wait <= 0) stopNow() else Handler(Looper.getMainLooper()).postDelayed(stopNow, wait)
        }

        /** Makes the service match the user's choice: running only if detection is on and usage access is granted. */
        fun reconcile(
            context: Context,
            enabled: Boolean,
        ) {
            if (enabled && UsageAccess.isGranted(context)) start(context) else stop(context)
        }
    }
}
