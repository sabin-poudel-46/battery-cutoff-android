package com.batterycutoff.service

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import com.batterycutoff.action.Notifications
import com.batterycutoff.core.Prefs

/**
 * Safety net: an inexact, non-wakeup alarm every ~15 min. If an aggressive OEM killed the
 * monitor, this restarts it. It only runs while the device is awake anyway, so it costs nothing.
 */
object Watchdog {
    private fun pi(ctx: Context) = PendingIntent.getBroadcast(
        ctx, 0, Intent(ctx, WatchdogReceiver::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun schedule(ctx: Context) {
        ctx.getSystemService(AlarmManager::class.java).setInexactRepeating(
            AlarmManager.ELAPSED_REALTIME,
            SystemClock.elapsedRealtime() + AlarmManager.INTERVAL_FIFTEEN_MINUTES,
            AlarmManager.INTERVAL_FIFTEEN_MINUTES,
            pi(ctx),
        )
    }

    fun cancel(ctx: Context) = ctx.getSystemService(AlarmManager::class.java).cancel(pi(ctx))
}

class WatchdogReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val prefs = Prefs(context)
        if (!prefs.enabled) { Watchdog.cancel(context); return }
        if (MonitorService.running) return
        prefs.log("Monitor was stopped by the system, restarting")
        if (!MonitorService.send(context)) {
            Notifications.ensureChannels(context)
            Notifications.alert(
                context, "Battery Cutoff was stopped",
                "Android stopped battery monitoring. Open the app and allow it to ignore battery optimisation.",
            )
        }
    }
}
