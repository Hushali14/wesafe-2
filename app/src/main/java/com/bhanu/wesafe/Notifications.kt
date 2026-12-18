package com.bhanu.wesafe

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent

@SuppressLint("MissingPermission")
object Notifications {
    private const val CH_SERVICE = "wesafe_service"
    private const val CH_ALERT = "wesafe_alert"
    private const val ALERT_ID = 2

    fun ensureChannels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_SERVICE, "WeSafe protection", NotificationManager.IMPORTANCE_LOW)
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_ALERT, "WeSafe emergency", NotificationManager.IMPORTANCE_HIGH)
        )
    }

    private fun openApp(ctx: Context): PendingIntent =
        PendingIntent.getActivity(
            ctx, 0, Intent(ctx, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

    fun service(ctx: Context, text: String): Notification =
        Notification.Builder(ctx, CH_SERVICE)
            .setSmallIcon(R.drawable.ic_stat_shield)
            .setContentTitle("WeSafe protection is on")
            .setContentText(text)
            .setContentIntent(openApp(ctx))
            .setOngoing(true)
            .build()

    fun alert(ctx: Context, text: String) {
        val n = Notification.Builder(ctx, CH_ALERT)
            .setSmallIcon(R.drawable.ic_stat_shield)
            .setContentTitle("WeSafe EMERGENCY")
            .setContentText(text)
            .setContentIntent(openApp(ctx))
            .setOngoing(true)
            .build()
        ctx.getSystemService(NotificationManager::class.java).notify(ALERT_ID, n)
    }

    fun clearAlert(ctx: Context) {
        ctx.getSystemService(NotificationManager::class.java).cancel(ALERT_ID)
    }
}
