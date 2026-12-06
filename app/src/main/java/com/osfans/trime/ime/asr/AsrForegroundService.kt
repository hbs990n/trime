/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.asr

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.osfans.trime.R
import timber.log.Timber

/**
 * Keeps the input method process in the foreground while a dictation round is running.
 *
 * Without this, hiding the keyboard or switching apps lets the system reclaim the IME process
 * (and, on newer Android versions, revoke background microphone access), which would cut the
 * recognition session off. The service itself does no recording: [AsrController] keeps owning
 * the microphone and the WebSocket, this only holds a persistent notification for the duration.
 */
class AsrForegroundService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        createChannel()
        startForeground(NOTIFICATION_ID, buildNotification())
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        super.onDestroy()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = ContextCompat.getSystemService(this, NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.asr_notification_channel),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.asr_notification_title)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification = NotificationCompat
        .Builder(this, CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_baseline_mic_24)
        .setContentTitle(getString(R.string.asr_notification_title))
        .setContentText(getString(R.string.asr_notification_text))
        .setOngoing(true)
        .setAutoCancel(false)
        .setCategory(Notification.CATEGORY_SERVICE)
        .setPriority(NotificationCompat.PRIORITY_LOW)
        .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        .build()

    companion object {
        private const val CHANNEL_ID = "asr-foreground"
        private const val NOTIFICATION_ID = 2441

        fun start(context: Context) {
            runCatching {
                ContextCompat.startForegroundService(context, Intent(context, AsrForegroundService::class.java))
            }.onFailure { Timber.w(it, "ASR: failed to start foreground service") }
        }

        fun stop(context: Context) {
            runCatching {
                context.stopService(Intent(context, AsrForegroundService::class.java))
            }.onFailure { Timber.w(it, "ASR: failed to stop foreground service") }
        }
    }
}
