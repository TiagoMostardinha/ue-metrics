package pt.ulr.probe.platform

import java.io.File
import java.util.concurrent.TimeUnit

/** Small helpers for running short commands; never throw, always time out. */
object Shell {
    /** Runs [cmd] and returns its exit code, or null if it could not run or timed out. */
    fun exitCode(cmd: List<String>, timeoutMs: Long = 5_000): Int? = try {
        // Send output to /dev/null; closing the pipe instead would kill chatty commands (e.g. ping) with SIGPIPE.
        val p = ProcessBuilder(cmd).redirectErrorStream(true)
            .redirectOutput(ProcessBuilder.Redirect.to(File("/dev/null")))
            .start()
        if (p.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) p.exitValue() else {
            p.destroyForcibly()
            null
        }
    } catch (e: Exception) {
        null
    }

    /** Whether a `su` binary exists (the phone is rooted). */
    fun rooted(): Boolean = listOf("/system/bin/su", "/system/xbin/su", "/sbin/su", "/debug_ramdisk/su")
        .any { File(it).exists() }

    /** Runs [command] as root; true only if it ran and exited 0. */
    fun su(command: String, timeoutMs: Long = 5_000): Boolean =
        rooted() && exitCode(listOf("su", "-c", command), timeoutMs) == 0

    /** One ICMP echo to [host]; null if ping could not run. */
    fun ping(host: String): Boolean? = exitCode(listOf("ping", "-c", "1", "-W", "2", host), 4_000)?.let { it == 0 }
}
