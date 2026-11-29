package com.batterycutoff.service

import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.content.ContextCompat
import com.batterycutoff.action.ActionExecutor
import com.batterycutoff.action.Notifications
import com.batterycutoff.core.BatteryReader
import com.batterycutoff.core.BatterySnapshot
import com.batterycutoff.core.CutoffAction
import com.batterycutoff.core.Decision
import com.batterycutoff.core.Prefs
import com.batterycutoff.core.TriggerEngine

/**
 * Foreground service that receives ACTION_BATTERY_CHANGED (only deliverable to a running,
 * dynamically registered receiver; it cannot be declared in the manifest). No polling: the
 * system pushes an update whenever level, plug state or temperature changes.
 */
class MonitorService : Service() {

    companion object {
        const val ACTION_REFRESH = "com.batterycutoff.REFRESH"
        const val ACTION_CANCEL = "com.batterycutoff.CANCEL"
        const val ACTION_RUN_NOW = "com.batterycutoff.RUN_NOW"
        const val ACTION_TEST = "com.batterycutoff.TEST"
        const val ACTION_STOP = "com.batterycutoff.STOP"

        @Volatile var running = false; private set
        /** Wall-clock deadline of the countdown, or 0 if none. Read by the UI. */
        @Volatile var pendingDeadline = 0L; private set
        @Volatile var pendingIsTest = false; private set

        /** Starts/refreshes the service. Returns false if Android refused a background start. */
        fun send(ctx: Context, action: String = ACTION_REFRESH): Boolean = try {
            ctx.startForegroundService(Intent(ctx, MonitorService::class.java).setAction(action))
            true
        } catch (e: Exception) {
            // Android 12+: ForegroundServiceStartNotAllowedException when started from the background
            // without an exemption (battery optimisation exemption avoids this).
            Prefs(ctx).log("Could not start monitor: ${e.javaClass.simpleName}")
            false
        }
    }

    private lateinit var prefs: Prefs
    private val handler = Handler(Looper.getMainLooper())
    private var last: BatterySnapshot? = null
    private var lastNotified: String? = null
    private var executing = false
    private var cpuLock: PowerManager.WakeLock? = null

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (i.action == Intent.ACTION_BATTERY_CHANGED) onBattery(BatteryReader.fromIntent(i))
        }
    }

    private val executeRunnable = Runnable { executeNow() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        Notifications.ensureChannels(this)
        running = true
        pingUi()
        goForeground("Starting…")
        // Registering returns the current sticky value immediately, so we evaluate right away.
        ContextCompat.registerReceiver(this, batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        goForeground(statusText())
        when (intent?.action) {
            ACTION_STOP -> { cancelPending("Monitoring turned off", rearm = false, quiet = true); stopIfIdle(); return START_NOT_STICKY }
            ACTION_CANCEL -> cancelPending("Cancelled by you, skipped until the battery is charged above ${prefs.threshold}%", rearm = false)
            ACTION_RUN_NOW -> if (pendingDeadline != 0L) { handler.removeCallbacks(executeRunnable); executeNow() }
            ACTION_TEST -> startCountdown(test = true, level = last?.level ?: BatteryReader.read(this)?.level ?: -1)
            else -> BatteryReader.read(this)?.let(::onBattery)
        }
        stopIfIdle()
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        pingUi()
        runCatching { unregisterReceiver(batteryReceiver) }
        handler.removeCallbacksAndMessages(null)
        if (pendingDeadline != 0L) Notifications.cancel(this, Notifications.ID_COUNTDOWN)
        pendingDeadline = 0L
        releaseCpu()
        super.onDestroy()
    }

    // ---------------------------------------------------------------------------------------

    private fun onBattery(s: BatterySnapshot) {
        if (s.level < 0) return
        last = s
        val threshold = prefs.threshold

        if (pendingDeadline != 0L) {
            when {
                s.charging -> cancelPending("Charger connected, cancelled", rearm = true)
                !pendingIsTest && s.level > threshold -> cancelPending("Battery back above $threshold%, cancelled", rearm = true)
            }
        } else if (prefs.enabled && !executing) {
            val wasArmed = prefs.armed
            val ev = TriggerEngine.evaluate(wasArmed, threshold, s)
            when (ev.decision) {
                Decision.REARMED -> { prefs.armed = true; prefs.log("Re-armed at ${s.level}% (above $threshold%)") }
                Decision.FIRE -> {
                    prefs.log("Battery reached ${s.level}% (cutoff $threshold%), triggering")
                    // `armed` stays true until the action actually runs, so if the process dies
                    // mid-countdown it fires again when it restarts.
                    startCountdown(test = false, level = s.level)
                }
                Decision.NONE -> if (ev.armed != wasArmed) prefs.armed = ev.armed
            }
        }
        updateMonitorNotification()
        stopIfIdle()
    }

    private fun startCountdown(test: Boolean, level: Int) {
        if (pendingDeadline != 0L || executing) return
        val grace = prefs.graceSeconds
        pendingIsTest = test
        if (test) prefs.log("Test started (${prefs.action.title})")
        if (grace <= 0) { pendingDeadline = System.currentTimeMillis(); executeNow(); return }

        pendingDeadline = System.currentTimeMillis() + grace * 1000L
        holdCpu(grace * 1000L + 30_000L)
        val what = describe(prefs.action)
        val title = if (test) "TEST: $what in ${grace}s" else "Battery $level%: $what in ${grace}s"
        val text = "Tap Cancel to skip. Plugging in a charger also cancels."
        runCatching {
            getSystemService(NotificationManager::class.java)
                .notify(Notifications.ID_COUNTDOWN, Notifications.countdown(this, pendingDeadline, title, text))
        }
        handler.postDelayed(executeRunnable, grace * 1000L)
        pingUi()
    }

    private fun cancelPending(reason: String, rearm: Boolean, quiet: Boolean = false) {
        if (pendingDeadline == 0L) return
        handler.removeCallbacks(executeRunnable)
        val wasTest = pendingIsTest
        pendingDeadline = 0L
        pendingIsTest = false
        Notifications.cancel(this, Notifications.ID_COUNTDOWN)
        releaseCpu()
        if (!wasTest) prefs.armed = rearm
        if (!quiet) prefs.log((if (wasTest) "Test: " else "") + reason)
        pingUi()
        updateMonitorNotification()
    }

    private fun executeNow() {
        if (executing) return
        val test = pendingIsTest
        pendingDeadline = 0L
        pendingIsTest = false
        Notifications.cancel(this, Notifications.ID_COUNTDOWN)
        pingUi()

        val action = prefs.action
        val level = last?.level ?: BatteryReader.read(this)?.level ?: -1
        if (!test) {
            prefs.armed = false
            prefs.lastTriggerAt = System.currentTimeMillis()
            prefs.lastTriggerLevel = level
        }
        executing = true
        holdCpu(30_000L)
        if (needsScreen(action)) wakeScreen()

        ActionExecutor.execute(
            this, action, level,
            onStep = { r -> prefs.log("${if (test) "Test · " else ""}${r.method}: ${if (r.ok) "OK" else "failed"} (${r.message})") },
            onDone = { r ->
                executing = false
                releaseCpu()
                if (!r.ok) Notifications.alert(this, "Battery Cutoff could not act", r.message)
                updateMonitorNotification()
                stopIfIdle()
            },
        )
    }

    // ---------------------------------------------------------------------------------------

    /** Touches a pref so the open UI (which listens to prefs) refreshes service/countdown status. */
    private fun pingUi() = prefs.sp.edit().putLong("svc_ping", System.nanoTime()).apply()

    private fun describe(a: CutoffAction) = when {
        a.isShutdown -> "Powering off"
        a == CutoffAction.LOCK_SCREEN -> "Locking screen"
        a == CutoffAction.POWER_MENU -> "Opening power menu"
        else -> "Alerting"
    }

    private fun needsScreen(a: CutoffAction) =
        a == CutoffAction.POWER_MENU || a == CutoffAction.POWER_OFF_ACCESSIBILITY || a == CutoffAction.AUTO

    @Suppress("DEPRECATION")
    private fun wakeScreen() {
        // The power menu has to be on screen to be tapped, so turn the display on briefly.
        runCatching {
            getSystemService(PowerManager::class.java).newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP or PowerManager.ON_AFTER_RELEASE,
                "BatteryCutoff:screen",
            ).acquire(12_000L)
        }
    }

    private fun holdCpu(ms: Long) {
        releaseCpu()
        cpuLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BatteryCutoff:countdown")
            .apply { setReferenceCounted(false); acquire(ms) }
    }

    private fun releaseCpu() {
        cpuLock?.let { if (it.isHeld) it.release() }
        cpuLock = null
    }

    private fun stopIfIdle() {
        if (!prefs.enabled && pendingDeadline == 0L && !executing) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun statusText(): String {
        val s = last
        val t = prefs.threshold
        val head = if (s == null) "Cutoff at $t%" else "Battery ${s.level}% · cutoff at $t%"
        return when {
            !prefs.enabled -> "Test mode"
            s?.charging == true -> "$head · charging"
            !prefs.armed -> "$head · triggered, re-arms above $t%"
            else -> "$head · ${describe(prefs.action).lowercase()} at $t%"
        }
    }

    private fun updateMonitorNotification() {
        val text = statusText()
        if (text == lastNotified) return
        lastNotified = text
        runCatching {
            getSystemService(NotificationManager::class.java)
                .notify(Notifications.ID_MONITOR, Notifications.monitor(this, text))
        }
    }

    private fun goForeground(text: String) {
        val n = Notifications.monitor(this, text)
        lastNotified = text
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(Notifications.ID_MONITOR, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(Notifications.ID_MONITOR, n)
            }
        } catch (e: Exception) {
            prefs.log("Android blocked the monitor from starting: ${e.javaClass.simpleName}")
            running = false
            stopSelf()
        }
    }
}
