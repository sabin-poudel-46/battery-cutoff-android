package com.batterycutoff.core

import android.content.Context
import android.content.SharedPreferences
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Settings + trigger state. Stored in *device-protected* storage so the monitor can read it
 * right after a reboot, before the phone is unlocked (Direct Boot).
 */
class Prefs(context: Context) {
    val sp: SharedPreferences = context.applicationContext
        .createDeviceProtectedStorageContext()
        .getSharedPreferences("cutoff", Context.MODE_PRIVATE)

    var enabled: Boolean
        get() = sp.getBoolean(K_ENABLED, false)
        set(v) = sp.edit().putBoolean(K_ENABLED, v).apply()

    var threshold: Int
        get() = sp.getInt(K_THRESHOLD, 15).coerceIn(1, 100)
        set(v) = sp.edit().putInt(K_THRESHOLD, v.coerceIn(1, 100)).apply()

    var action: CutoffAction
        get() = runCatching { CutoffAction.valueOf(sp.getString(K_ACTION, null)!!) }
            .getOrDefault(CutoffAction.AUTO)
        set(v) = sp.edit().putString(K_ACTION, v.name).apply()

    /** Seconds of cancellable countdown before acting. */
    var graceSeconds: Int
        get() = sp.getInt(K_GRACE, 15).coerceIn(0, 120)
        set(v) = sp.edit().putInt(K_GRACE, v.coerceIn(0, 120)).apply()

    var armed: Boolean
        get() = sp.getBoolean(K_ARMED, true)
        set(v) { sp.edit().putBoolean(K_ARMED, v).commit() }

    var lastTriggerAt: Long
        get() = sp.getLong(K_LAST_AT, 0L)
        set(v) = sp.edit().putLong(K_LAST_AT, v).apply()

    var lastTriggerLevel: Int
        get() = sp.getInt(K_LAST_LEVEL, -1)
        set(v) = sp.edit().putInt(K_LAST_LEVEL, v).apply()

    var rootConfirmed: Boolean
        get() = sp.getBoolean(K_ROOT, false)
        set(v) = sp.edit().putBoolean(K_ROOT, v).apply()

    val logLines: List<String>
        get() = sp.getString(K_LOG, "")!!.split('\n').filter { it.isNotBlank() }

    fun log(message: String) {
        val stamp = SimpleDateFormat("MMM d HH:mm:ss", Locale.getDefault()).format(Date())
        val lines = (listOf("$stamp  $message") + logLines).take(40)
        sp.edit().putString(K_LOG, lines.joinToString("\n")).apply()
        android.util.Log.i("BatteryCutoff", message)
    }

    fun clearLog() = sp.edit().remove(K_LOG).apply()

    companion object {
        const val K_ENABLED = "enabled"
        const val K_THRESHOLD = "threshold"
        const val K_ACTION = "action"
        const val K_GRACE = "grace"
        const val K_ARMED = "armed"
        const val K_LAST_AT = "last_at"
        const val K_LAST_LEVEL = "last_level"
        const val K_ROOT = "root_ok"
        const val K_LOG = "log"
    }
}
