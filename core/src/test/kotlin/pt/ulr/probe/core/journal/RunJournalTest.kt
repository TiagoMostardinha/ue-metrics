package pt.ulr.probe.core.journal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import pt.ulr.probe.core.Clock
import pt.ulr.probe.core.schema.DeviceInfo
import pt.ulr.probe.core.schema.Event
import pt.ulr.probe.core.schema.EventKind
import pt.ulr.probe.core.schema.PathSnapshot
import pt.ulr.probe.core.schema.Radio
import pt.ulr.probe.core.schema.RecordCodec
import pt.ulr.probe.core.schema.RunResume
import pt.ulr.probe.core.schema.RunStart
import pt.ulr.probe.core.schema.RunStop
import pt.ulr.probe.core.schema.TestSettings
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class FakeClock(var wall: Long = 1_796_319_660_000, var mono: Long = 1_000) : Clock {
    override fun wallMs() = wall
    override fun monoMs() = mono
    fun advance(ms: Long) {
        wall += ms
        mono += ms
    }
}

/** US-003: write-ahead run journal. */
class RunJournalTest {
    @get:Rule val tmp = TemporaryFolder()
    private val runId = "ue01-20261203T174005Z"
    private val clock = FakeClock()

    private fun journal(boot: String = "3f2a91c0") = RunJournal(tmp.root, "ue01", runId, boot, clock)

    private fun RunJournal.start() = append {
        RunStart(dev = it.dev, runId = it.runId, seq = it.seq, ts = it.ts, monoMs = it.monoMs, bootId = it.bootId,
            label = null, settings = TestSettings(server = "10.45.0.1"),
            device = DeviceInfo("Pixel 7", "14", "0.1.0", "3.20", true),
            path = PathSnapshot("off", "NR_SA", "00101", "10.45.0.7"))
    }

    private fun RunJournal.radio() = append {
        Radio(dev = it.dev, runId = it.runId, seq = it.seq, ts = it.ts, monoMs = it.monoMs, bootId = it.bootId,
            rat = "NR_SA", dataState = "CONNECTED", plmn = "00101", pci = 1, nci = null, nrarfcn = 650016,
            band = 78, ssRsrp = -100.0, ssRsrq = -11.0, ssSinr = 8.0, ageMs = 200)
    }

    private fun RunJournal.event() = append {
        Event(dev = it.dev, runId = it.runId, seq = it.seq, ts = it.ts, monoMs = it.monoMs, bootId = it.bootId,
            kind = EventKind.CELL_LOST, detail = null)
    }

    private fun seqs(f: File) = f.readLines().map { RecordCodec.decode(it).seq }

    @Test
    fun `seq is gap-free from 1 and every line is a valid record`() {
        journal().use { j ->
            j.start()
            repeat(10) { j.radio(); clock.advance(1000) }
            assertEquals(11, j.lastSeq)
        }
        assertEquals((1L..11L).toList(), seqs(File(tmp.root, "$runId/phone.jsonl")))
    }

    @Test
    fun `concurrent writers still get a gap-free seq`() {
        val j = journal()
        val pool = Executors.newFixedThreadPool(4)
        repeat(400) { pool.submit { j.radio() } }
        pool.shutdown()
        assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS))
        j.close()
        assertEquals((1L..400L).toList(), seqs(j.file).sorted())
        assertEquals((1L..400L).toList(), seqs(j.file))
    }

    @Test
    fun `important records are fsynced at once and 1 Hz records at most every 5 s`() {
        journal().use { j ->
            j.start()
            val afterStart = j.syncCount
            repeat(4) { j.radio(); clock.advance(1000) }
            assertEquals(afterStart, j.syncCount)
            j.radio() // 4 s after the start sync ... still inside the window
            clock.advance(1000)
            j.radio() // 5 s: due
            assertEquals(afterStart + 1, j.syncCount)
            j.event()
            assertEquals(afterStart + 2, j.syncCount)
        }
    }

    @Test
    fun `a cut-off last line is moved aside and seq continues after the last valid line`() {
        journal().use { j -> j.start(); repeat(3) { j.radio() } }
        val f = File(tmp.root, "$runId/phone.jsonl")
        f.appendText("{\"v\":1,\"type\":\"radio\",\"dev\":\"ue01\",\"run_")

        journal(boot = "9b01aa7e").use { j ->
            assertEquals(4, j.recovery.lastSeq)
            assertTrue(j.recovery.corruptBytes > 0)
            assertTrue(j.recovery.needsResume)
            assertEquals("3f2a91c0", j.recovery.lastBootId)
            j.append {
                RunResume(dev = it.dev, runId = it.runId, seq = it.seq, ts = it.ts, monoMs = it.monoMs,
                    bootId = it.bootId, prevBootId = j.recovery.lastBootId, lastSeqBefore = j.recovery.lastSeq,
                    reason = "process_restart")
            }
        }
        assertEquals((1L..5L).toList(), seqs(f))
        assertTrue(File(tmp.root, "$runId/phone.jsonl.corrupt").readText().startsWith("{\"v\":1"))
    }

    @Test
    fun `a stopped run does not need resuming`() {
        journal().use { j ->
            j.start()
            j.append {
                RunStop(dev = it.dev, runId = it.runId, seq = it.seq, ts = it.ts, monoMs = it.monoMs,
                    bootId = it.bootId, reason = "ui", finalSeq = it.seq, counts = emptyMap())
            }
        }
        journal().use { j ->
            assertFalse(j.recovery.needsResume)
            assertTrue(j.recovery.hasRunStop)
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun `a record that ignores its envelope is rejected`() {
        journal().use { j ->
            j.append { RunStop(dev = it.dev, runId = it.runId, seq = 99, ts = it.ts, monoMs = it.monoMs,
                bootId = it.bootId, reason = "ui", finalSeq = 99, counts = emptyMap()) }
        }
    }

    @Test
    fun `an invalid record is never written`() {
        journal().use { j ->
            try {
                j.append { RunStop(dev = it.dev, runId = it.runId, seq = it.seq, ts = it.ts, monoMs = it.monoMs,
                    bootId = it.bootId, reason = "ui", finalSeq = it.seq + 1, counts = emptyMap()) }
            } catch (expected: Exception) {
                // final_seq must equal seq
            }
            assertEquals(0, j.lastSeq)
            j.radio()
        }
        assertEquals(listOf(1L), seqs(File(tmp.root, "$runId/phone.jsonl")))
    }
}
