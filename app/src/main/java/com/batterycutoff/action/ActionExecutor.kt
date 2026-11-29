package com.batterycutoff.action

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.batterycutoff.core.CutoffAction
import com.batterycutoff.core.Prefs
import com.batterycutoff.core.Requirement
import com.batterycutoff.service.CutoffAccessibilityService
import kotlin.concurrent.thread

data class ActionResult(val ok: Boolean, val method: String, val message: String)

data class Readiness(val ready: Boolean, val detail: String)

/**
 * Runs the configured cutoff action. Each action is a chain of methods tried in order until one
 * succeeds, so a failure (e.g. Shizuku stopped after a reboot) still ends in the closest
 * achievable result instead of nothing.
 */
object ActionExecutor {

    private val main = Handler(Looper.getMainLooper())

    private fun interface Step {
        fun run(ctx: Context, done: (ActionResult) -> Unit)
    }

    // ---------- individual methods ----------

    private val shizukuStep = Step { _, done ->
        thread(name = "cutoff-shizuku") {
            val (ok, out) = ShizukuBridge.run(RootShell.SHUTDOWN_CMD)
            main.post { done(ActionResult(ok, "Shizuku shutdown", if (ok) "Shutdown command sent" else out)) }
        }
    }

    private val rootStep = Step { _, done ->
        thread(name = "cutoff-root") {
            val (ok, out) = RootShell.run(RootShell.SHUTDOWN_CMD)
            main.post { done(ActionResult(ok, "Root shutdown", if (ok) "Shutdown command sent" else out)) }
        }
    }

    private val a11yPowerOffStep = Step { _, done ->
        val svc = CutoffAccessibilityService.instance
        if (svc == null) done(ActionResult(false, "Tap Power off", "Accessibility service is not enabled"))
        else svc.assistedPowerOff { ok, msg -> done(ActionResult(ok, "Tap Power off", msg)) }
    }

    private val lockStep = Step { _, done ->
        val svc = CutoffAccessibilityService.instance
        val ok = svc?.lockScreen() == true
        done(ActionResult(ok, "Lock screen", if (ok) "Screen locked" else if (svc == null) "Accessibility service is not enabled" else "Lock action refused"))
    }

    private val powerMenuStep = Step { _, done ->
        val svc = CutoffAccessibilityService.instance
        val ok = svc?.openPowerMenu() == true
        done(ActionResult(ok, "Power menu", if (ok) "Power menu opened" else if (svc == null) "Accessibility service is not enabled" else "Power menu action refused"))
    }

    private fun alertStep(level: Int, why: String) = Step { ctx, done ->
        Notifications.alert(
            ctx,
            "Battery at $level% — power off your phone",
            if (why.isBlank()) "Your Battery Cutoff level was reached." else "Your Battery Cutoff level was reached. $why",
        )
        done(ActionResult(true, "Alert", "Notification shown"))
    }

    // ---------- chains ----------

    private fun chainFor(ctx: Context, action: CutoffAction, level: Int): List<Step> {
        val prefs = Prefs(ctx)
        val fallbackNote = "Automatic power off could not run, see the app for details."
        return when (action) {
            CutoffAction.AUTO -> buildList {
                if (ShizukuBridge.hasPermission()) add(shizukuStep)
                if (prefs.rootConfirmed) add(rootStep)
                if (CutoffAccessibilityService.instance != null) { add(a11yPowerOffStep); add(lockStep) }
                add(alertStep(level, fallbackNote))
            }
            CutoffAction.POWER_OFF_SHIZUKU -> listOf(shizukuStep, lockStep, alertStep(level, fallbackNote))
            CutoffAction.POWER_OFF_ROOT -> listOf(rootStep, lockStep, alertStep(level, fallbackNote))
            CutoffAction.POWER_OFF_ACCESSIBILITY -> listOf(a11yPowerOffStep, lockStep, alertStep(level, fallbackNote))
            CutoffAction.LOCK_SCREEN -> listOf(lockStep, alertStep(level, "The screen could not be locked."))
            CutoffAction.POWER_MENU -> listOf(powerMenuStep, alertStep(level, "The power menu could not be opened."))
            CutoffAction.ALERT_ONLY -> listOf(alertStep(level, ""))
        }
    }

    /** Executes [action]; [onStep] gets every attempt (for the log), [onDone] the final one. Main thread. */
    fun execute(
        ctx: Context,
        action: CutoffAction,
        level: Int,
        onStep: (ActionResult) -> Unit,
        onDone: (ActionResult) -> Unit,
    ) {
        val steps = chainFor(ctx, action, level)
        fun runAt(i: Int) {
            steps[i].run(ctx) { r ->
                onStep(r)
                if (r.ok || i == steps.lastIndex) onDone(r) else runAt(i + 1)
            }
        }
        runAt(0)
    }

    // ---------- status for the UI ----------

    fun accessibilityReady() = CutoffAccessibilityService.instance != null

    fun readiness(ctx: Context, action: CutoffAction): Readiness {
        val prefs = Prefs(ctx)
        return when (action.requirement) {
            Requirement.NONE -> Readiness(true, "Ready")
            Requirement.ACCESSIBILITY ->
                if (accessibilityReady()) Readiness(true, "Ready") else Readiness(false, "Turn on the Accessibility service")
            Requirement.SHIZUKU -> when {
                !ShizukuBridge.isRunning() -> Readiness(false, "Shizuku is not running")
                !ShizukuBridge.hasPermission() -> Readiness(false, "Grant Shizuku permission")
                else -> Readiness(true, "Ready")
            }
            Requirement.ROOT ->
                if (prefs.rootConfirmed) Readiness(true, "Ready") else Readiness(false, "Tap \"Check root\"")
            Requirement.ANY -> when {
                ShizukuBridge.hasPermission() -> Readiness(true, "Will use Shizuku (real shutdown)")
                prefs.rootConfirmed -> Readiness(true, "Will use root (real shutdown)")
                accessibilityReady() -> Readiness(true, "Will tap Power off via Accessibility")
                else -> Readiness(false, "Nothing set up yet, will only alert. Turn on Accessibility.")
            }
        }
    }
}
