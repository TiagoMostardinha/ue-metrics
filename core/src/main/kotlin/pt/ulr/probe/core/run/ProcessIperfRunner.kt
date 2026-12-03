package pt.ulr.probe.core.run

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import pt.ulr.probe.core.Clock
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicLong

/**
 * Runs the iperf3 executable as a child process and streams its stdout lines.
 *
 * The process is killed when it runs past `hardLimitMs`, when it prints nothing for
 * `silenceLimitMs`, or when the calling coroutine is cancelled, so a hang at the cell edge can
 * never stall the walk. stderr is merged into stdout; the parser skips non-JSON lines.
 */
class ProcessIperfRunner(
    private val executable: File,
    private val environment: Map<String, String> = emptyMap(),
    private val clock: Clock,
    private val pollMs: Long = 100,
) : IperfRunner {

    override suspend fun run(
        args: List<String>,
        hardLimitMs: Long,
        silenceLimitMs: Long,
        onLine: (String) -> Unit,
    ): ExecResult = withContext(Dispatchers.IO) {
        if (!executable.canExecute()) {
            return@withContext ExecResult(exitCode = null, execError = "not executable: ${executable.path}")
        }
        val process = try {
            ProcessBuilder(listOf(executable.path) + args)
                .redirectErrorStream(true)
                .apply { environment().putAll(environment) }
                .start()
        } catch (e: IOException) {
            return@withContext ExecResult(exitCode = null, execError = e.message ?: "cannot start iperf3")
        }
        // Lines are delivered under this lock only while the run is open, so nothing reaches
        // onLine after run() returns.
        val lock = Any()
        var open = true
        val readFailure = AtomicReference<Throwable?>(null)
        val started = clock.monoMs()
        val lastOutput = AtomicLong(started)
        // A plain daemon thread: a blocking read can't be cancelled, and a killed process's
        // children may keep the pipe open, so the caller must never wait on it unboundedly.
        val reader = Thread({
            try {
                process.inputStream.bufferedReader().useLines { lines ->
                    lines.forEach { line ->
                        lastOutput.set(clock.monoMs())
                        synchronized(lock) {
                            if (!open) return@useLines
                            // Errors from onLine (e.g. the run file can't be written) must end the run.
                            try {
                                onLine(line)
                            } catch (e: Throwable) {
                                readFailure.set(e)
                                return@useLines
                            }
                        }
                    }
                }
            } catch (e: IOException) {
                // Reading the pipe failed: on Android the stream is closed when the process exits,
                // which can interrupt a read in progress. The output is over; nothing to report.
            }
        }, "iperf3-stdout").apply { isDaemon = true; start() }
        try {
            var timedOut = false
            while (process.isAlive) {
                val now = clock.monoMs()
                if (now - started > hardLimitMs || now - lastOutput.get() > silenceLimitMs) {
                    timedOut = true
                    kill(process)
                    break
                }
                delay(pollMs)
            }
            reader.join(READER_GRACE_MS)
            synchronized(lock) { open = false }
            readFailure.get()?.let { throw it }
            ExecResult(exitCode = if (timedOut) null else process.waitFor(), timedOut = timedOut)
        } finally {
            synchronized(lock) { open = false }
            if (process.isAlive) kill(process)
        }
    }

    private fun kill(p: Process) {
        p.destroy()
        if (!p.waitFor(500, TimeUnit.MILLISECONDS)) p.destroyForcibly()
    }

    private companion object {
        /** How long to wait for the last output after the process ends or is killed. */
        const val READER_GRACE_MS = 1_000L
    }
}
