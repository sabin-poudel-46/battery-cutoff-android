package com.batterycutoff.action

import android.content.pm.PackageManager
import rikka.shizuku.Shizuku
import java.util.concurrent.TimeUnit

/**
 * Shizuku runs a helper process as the ADB "shell" user, which holds android.permission.REBOOT.
 * That lets a normal (non-rooted) app run `svc power shutdown`, a real shutdown.
 */
object ShizukuBridge {
    const val REQUEST_CODE = 4242

    fun isRunning(): Boolean = runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    fun hasPermission(): Boolean = isRunning() && runCatching {
        !Shizuku.isPreV11() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    fun requestPermission() = runCatching { Shizuku.requestPermission(REQUEST_CODE) }

    /** Blocks; call off the main thread. */
    fun run(cmd: String): Pair<Boolean, String> {
        if (!isRunning()) return false to "Shizuku is not running"
        if (!hasPermission()) return false to "Shizuku permission not granted"
        return try {
            // newProcess is private since Shizuku API 13 but still the simplest way to run a shell command.
            val m = Shizuku::class.java.getDeclaredMethod(
                "newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java,
            ).apply { isAccessible = true }
            val p = m.invoke(null, arrayOf("sh", "-c", cmd), null, null) as Process
            val finished = p.waitFor(15, TimeUnit.SECONDS)
            val out = runCatching { p.inputStream.bufferedReader().readText().trim() }.getOrDefault("")
            if (!finished) false to "timed out" else (p.exitValue() == 0) to out
        } catch (e: Throwable) {
            false to (e.cause?.message ?: e.message ?: e.javaClass.simpleName)
        }
    }
}
