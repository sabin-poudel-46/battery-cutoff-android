package com.batterycutoff.action

import java.util.concurrent.TimeUnit

object RootShell {
    const val SHUTDOWN_CMD = "svc power shutdown || reboot -p"

    /** Runs [cmd] through `su`. Blocks; call off the main thread. Returns (exitCode==0, output). */
    fun run(cmd: String, timeoutSec: Long = 15): Pair<Boolean, String> = try {
        val p = ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start()
        val finished = p.waitFor(timeoutSec, TimeUnit.SECONDS)
        val out = runCatching { p.inputStream.bufferedReader().readText().trim() }.getOrDefault("")
        if (!finished) { p.destroy(); false to "timed out (root prompt not answered?)" }
        else (p.exitValue() == 0) to out
    } catch (e: Exception) {
        false to (e.message ?: "su not found")
    }

    /** True if `su` grants uid 0. May show the root manager's grant prompt. */
    fun check(): Boolean = run("id").let { (ok, out) -> ok && out.contains("uid=0") }
}
