package com.batterycutoff.service

import android.accessibilityservice.AccessibilityService
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import java.util.Locale

/**
 * Idle unless a cutoff is running: it ignores every event while no power-off session is active.
 * On a cutoff it can lock the screen, open the power menu, or open the menu and tap "Power off".
 */
class CutoffAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile var instance: CutoffAccessibilityService? = null
            private set

        private const val SESSION_TIMEOUT_MS = 9_000L
        private const val MIN_CLICK_GAP_MS = 800L
        private const val SETTLE_AFTER_CLICK_MS = 3_000L
        private const val MAX_CLICKS = 3

        /** Labels of the power-off button in the system power menu (lower-case, many languages). */
        private val POWER_OFF_LABELS = listOf(
            "power off", "shut down", "shutdown", "turn off", "switch off", "power down",
            "apagar", "desligar", "ausschalten", "éteindre", "eteindre", "spegni", "uitschakelen",
            "wyłącz", "vypnout", "kikapcsolás", "oprire", "stäng av", "slå av", "sluk", "sammuta",
            "выключить", "выключение", "вимкнути", "изключване", "kapat", "matikan", "tắt nguồn",
            "patayin", "关机", "關機", "电源关闭", "電源を切る", "전원 끄기", "ปิดเครื่อง",
            "إيقاف التشغيل", "ايقاف التشغيل", "כיבוי", "बंद करें", "पावर बंद", "स्विच ऑफ़",
            "বন্ধ করুন", "बन्द गर्नुहोस्", "पावर अफ",
        )
        /** Extra labels accepted only after the first tap (confirmation dialogs). */
        private val CONFIRM_LABELS = listOf("ok", "confirm", "yes", "power off", "shut down", "turn off")
        private val EXCLUDE = listOf("restart", "reboot", "neustart", "emergency", "sos", "lockdown", "reiniciar", "redémarrer")
    }

    private val handler = Handler(Looper.getMainLooper())

    private class Session(val startedAt: Long, val callback: (Boolean, String) -> Unit) {
        var clicks = 0
        var lastClickAt = 0L
    }
    private var session: Session? = null

    override fun onServiceConnected() {
        instance = this
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        session?.let { finish(it, false, "Accessibility service stopped") }
        super.onDestroy()
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    override fun onInterrupt() {}

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Only react while a power-off session is active; scan soon after the window changes.
        if (session != null) {
            handler.removeCallbacks(scanTick)
            handler.postDelayed(scanTick, 150)
        }
    }

    fun lockScreen(): Boolean = performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)

    fun openPowerMenu(): Boolean = performGlobalAction(GLOBAL_ACTION_POWER_DIALOG)

    /** Opens the power menu and taps the power-off button (and a confirmation, if the brand shows one). */
    fun assistedPowerOff(callback: (Boolean, String) -> Unit) {
        if (session != null) { callback(false, "A power-off attempt is already running"); return }
        if (!openPowerMenu()) { callback(false, "Android refused to open the power menu"); return }
        session = Session(SystemClock.uptimeMillis(), callback)
        handler.postDelayed(scanTick, 600)
    }

    private val scanTick = object : Runnable {
        override fun run() {
            val s = session ?: return
            val now = SystemClock.uptimeMillis()
            if (s.clicks > 0 && now - s.lastClickAt > SETTLE_AFTER_CLICK_MS) {
                // Tapped, and no further confirmation appeared: the phone is shutting down.
                finish(s, true, "Tapped Power off"); return
            }
            if (now - s.startedAt > SESSION_TIMEOUT_MS) {
                if (s.clicks > 0) finish(s, true, "Tapped Power off")
                else {
                    performGlobalAction(GLOBAL_ACTION_BACK) // close the menu we opened
                    finish(s, false, "Could not find a Power off button in the power menu (this phone may use a slider)")
                }
                return
            }
            if (now - s.lastClickAt >= MIN_CLICK_GAP_MS) {
                val target = findTarget(allowConfirm = s.clicks > 0)
                if (target != null && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    s.clicks++
                    s.lastClickAt = now
                    if (s.clicks >= MAX_CLICKS) { finish(s, true, "Tapped Power off"); return }
                }
            }
            handler.postDelayed(this, 300)
        }
    }

    private fun finish(s: Session, ok: Boolean, msg: String) {
        if (session !== s) return
        session = null
        handler.removeCallbacks(scanTick)
        s.callback(ok, msg)
    }

    private fun findTarget(allowConfirm: Boolean): AccessibilityNodeInfo? {
        val roots = runCatching {
            windows.filter { isSystemWindow(it) }.mapNotNull { it.root }
        }.getOrDefault(emptyList()).ifEmpty { listOfNotNull(rootInActiveWindow).filter { isSystemPackage(it.packageName) } }

        for (root in roots) {
            val stack = ArrayDeque<AccessibilityNodeInfo>().apply { add(root) }
            var visited = 0
            while (stack.isNotEmpty() && visited < 1500) {
                val node = stack.removeLast(); visited++
                if (node.isVisibleToUser && matches(node, allowConfirm)) clickableSelfOrParent(node)?.let { return it }
                for (i in node.childCount - 1 downTo 0) node.getChild(i)?.let(stack::add)
            }
        }
        return null
    }

    private fun isSystemWindow(w: AccessibilityWindowInfo): Boolean =
        w.type == AccessibilityWindowInfo.TYPE_SYSTEM || isSystemPackage(w.root?.packageName)

    private fun isSystemPackage(pkg: CharSequence?): Boolean {
        val p = pkg?.toString() ?: return false
        if (p == packageName) return false
        return p == "android" || p.contains("systemui") || p.contains("globalactions") || p.contains("powermenu")
    }

    private fun matches(node: AccessibilityNodeInfo, allowConfirm: Boolean): Boolean {
        val candidates = listOfNotNull(node.text, node.contentDescription)
            .map { it.toString().trim().lowercase(Locale.ROOT) }
            .filter { it.isNotEmpty() && it.length <= 40 }
        return candidates.any { t ->
            if (EXCLUDE.any { t.contains(it) }) return@any false
            val labels = if (allowConfirm) POWER_OFF_LABELS + CONFIRM_LABELS else POWER_OFF_LABELS
            labels.any { l -> t == l || (t.startsWith(l) && t.length <= l.length + 12) || (l.length >= 6 && t.contains(l) && t.length <= l.length + 16) }
        }
    }

    private fun clickableSelfOrParent(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var n: AccessibilityNodeInfo? = node
        var depth = 0
        while (n != null && depth < 5) {
            if (n.isClickable && n.isEnabled) return n
            n = n.parent; depth++
        }
        return null
    }
}
