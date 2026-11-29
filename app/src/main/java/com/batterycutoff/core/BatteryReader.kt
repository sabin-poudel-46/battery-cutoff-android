package com.batterycutoff.core

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager

object BatteryReader {
    /** Reads the sticky ACTION_BATTERY_CHANGED broadcast; no receiver is kept registered. */
    fun read(context: Context): BatterySnapshot? =
        context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let(::fromIntent)

    fun fromIntent(i: Intent): BatterySnapshot {
        val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100).takeIf { it > 0 } ?: 100
        val pct = if (level < 0) -1 else (level * 100f / scale).toInt().coerceIn(0, 100)
        val status = i.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)
        val plugged = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
        val charging = plugged != 0 || status == BatteryManager.BATTERY_STATUS_CHARGING
        val source = when (plugged) {
            BatteryManager.BATTERY_PLUGGED_AC -> "charger"
            BatteryManager.BATTERY_PLUGGED_USB -> "USB"
            BatteryManager.BATTERY_PLUGGED_WIRELESS -> "wireless"
            0 -> null
            else -> "dock"
        }
        val text = when {
            status == BatteryManager.BATTERY_STATUS_FULL && plugged != 0 -> "Full · on $source"
            status == BatteryManager.BATTERY_STATUS_CHARGING -> "Charging" + (source?.let { " · $it" } ?: "")
            plugged != 0 -> "Plugged in ($source), not charging"
            else -> "Discharging"
        }
        return BatterySnapshot(pct, charging, text)
    }
}
