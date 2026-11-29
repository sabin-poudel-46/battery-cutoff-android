package com.batterycutoff.action

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.batterycutoff.R
import com.batterycutoff.service.MonitorService
import com.batterycutoff.ui.MainActivity

object Notifications {
    const val CH_MONITOR = "monitor"
    const val CH_ALERT = "alert"
    const val ID_MONITOR = 1
    const val ID_COUNTDOWN = 2
    const val ID_ALERT = 3

    fun ensureChannels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_MONITOR, "Battery monitoring", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Ongoing notification while the battery is being watched"
                setShowBadge(false)
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_ALERT, "Cutoff alerts", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Countdown before the phone powers off, and low-battery alerts"
                enableVibration(true)
            }
        )
    }

    private fun openApp(ctx: Context) = PendingIntent.getActivity(
        ctx, 0, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun serviceAction(ctx: Context, action: String, req: Int) = PendingIntent.getForegroundService(
        ctx, req, Intent(ctx, MonitorService::class.java).setAction(action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun monitor(ctx: Context, text: String): Notification =
        Notification.Builder(ctx, CH_MONITOR)
            .setSmallIcon(R.drawable.ic_stat_battery)
            .setContentTitle("Battery Cutoff is watching")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(openApp(ctx))
            .setCategory(Notification.CATEGORY_SERVICE)
            .build()

    fun countdown(ctx: Context, deadline: Long, title: String, text: String): Notification =
        Notification.Builder(ctx, CH_ALERT)
            .setSmallIcon(R.drawable.ic_stat_battery)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setWhen(deadline)
            .setShowWhen(true)
            .setUsesChronometer(true)
            .setChronometerCountDown(true)
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_ALARM)
            .setContentIntent(openApp(ctx))
            .addAction(Notification.Action.Builder(null, "Cancel", serviceAction(ctx, MonitorService.ACTION_CANCEL, 10)).build())
            .addAction(Notification.Action.Builder(null, "Do it now", serviceAction(ctx, MonitorService.ACTION_RUN_NOW, 11)).build())
            .build()

    fun alert(ctx: Context, title: String, text: String) {
        val n = Notification.Builder(ctx, CH_ALERT)
            .setSmallIcon(R.drawable.ic_stat_battery)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setCategory(Notification.CATEGORY_ALARM)
            .setContentIntent(openApp(ctx))
            .setAutoCancel(true)
            .build()
        runCatching { ctx.getSystemService(NotificationManager::class.java).notify(ID_ALERT, n) }
    }

    fun cancel(ctx: Context, id: Int) = ctx.getSystemService(NotificationManager::class.java).cancel(id)
}
