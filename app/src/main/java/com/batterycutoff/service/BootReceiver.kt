package com.batterycutoff.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.batterycutoff.core.Prefs

/** Restarts monitoring after a reboot (even before unlock, via LOCKED_BOOT_COMPLETED) or an app update. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val prefs = Prefs(context)
        if (!prefs.enabled) return
        if (intent.action == Intent.ACTION_LOCKED_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            prefs.log(if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) "App updated, monitoring resumed" else "Phone booted, monitoring resumed")
        }
        MonitorService.send(context)
        Watchdog.schedule(context)
    }
}
