package pt.ulr.probe.core.run

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import pt.ulr.probe.core.Clock
import java.io.File

/** US-007: the real child-process runner, driven by small shell scripts standing in for iperf3. */
class ProcessIperfRunnerTest {
    @get:Rule val tmp = TemporaryFolder()
    private val fixtures = File(System.getProperty("repoRoot"), "fixtures/iperf")

    private val wallClock = object : Clock {
        override fun wallMs() = System.currentTimeMillis()
        override fun monoMs() = System.nanoTime() / 1_000_000
    }

    private fun script(body: String): File = tmp.newFile("fake-iperf3.sh").apply {
        writeText("#!/bin/sh\n$body\n")
        setExecutable(true)
    }

    @Test
    fun `streams every line and returns the exit code`() = runBlocking {
        val exe = script("cat '${File(fixtures, "ul_ok.jsonl").path}'; exit 0")
        val lines = mutableListOf<String>()
        val r = ProcessIperfRunner(exe, clock = wallClock).run(listOf("-c", "x"), 5_000, 3_000) { lines += it }
        assertEquals(0, r.exitCode)
        assertFalse(r.timedOut)
        assertEquals(File(fixtures, "ul_ok.jsonl").readLines(), lines)
    }

    @Test
    fun `passes the arguments and the environment`() = runBlocking {
        val exe = script("echo \"\$TMPDIR \$@\"")
        val lines = mutableListOf<String>()
        ProcessIperfRunner(exe, mapOf("TMPDIR" to "/cache"), wallClock).run(listOf("-c", "10.45.0.1"), 5_000, 3_000) { lines += it }
        assertEquals(listOf("/cache -c 10.45.0.1"), lines)
    }

    @Test
    fun `a silent process is killed after the silence limit`() = runBlocking {
        val exe = script("echo started; sleep 30")
        val t0 = System.nanoTime()
        val r = ProcessIperfRunner(exe, clock = wallClock).run(emptyList(), 20_000, 500) { }
        assertTrue(r.timedOut)
        assertNull(r.exitCode)
        assertTrue("took too long", (System.nanoTime() - t0) / 1_000_000 < 5_000)
    }

    @Test
    fun `a chatty process is killed at the hard limit`() = runBlocking {
        val exe = script("while true; do echo tick; sleep 0.1; done")
        val r = ProcessIperfRunner(exe, clock = wallClock).run(emptyList(), 700, 5_000) { }
        assertTrue(r.timedOut)
    }

    @Test
    fun `a missing executable is an exec error, not an exception`() = runBlocking {
        val r = ProcessIperfRunner(File(tmp.root, "missing"), clock = wallClock).run(emptyList(), 1_000, 1_000) { }
        assertNotNull(r.execError)
        assertNull(r.exitCode)
    }

    @Test
    fun `an error from onLine is reported, so a failing run file ends the run`() = runBlocking {
        val exe = script("echo one; echo two")
        val e = runCatching {
            ProcessIperfRunner(exe, clock = wallClock).run(emptyList(), 5_000, 3_000) { throw java.io.IOException("disk full") }
        }.exceptionOrNull()
        assertEquals("disk full", e?.message)
    }
}
