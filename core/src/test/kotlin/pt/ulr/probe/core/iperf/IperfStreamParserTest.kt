package pt.ulr.probe.core.iperf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** US-002: parsing `--json-stream` output keeps every completed interval, whatever happens. */
class IperfStreamParserTest {
    private val dir = File(System.getProperty("repoRoot"), "fixtures/iperf")
    private fun parse(name: String) = IperfStreamParser.parseAll(File(dir, name).readText())

    @Test
    fun `complete UL test excludes the omitted second and reads the server's receiver rate`() {
        val run = parse("ul_ok.jsonl")
        assertTrue(run.started && run.ended)
        assertNull(run.error)
        assertEquals("ue01-20261203T174005Z/ul/1", run.extraData)
        assertEquals("10.45.0.7", run.localHost)
        val s = run.summarize()
        assertEquals(4, s.nIv)
        assertEquals(288000L + 290000 + 286000 + 289500, s.bytes)
        assertEquals((288000.0 + 290000 + 286000 + 289500) * 8 / 4, s.bps!!, 0.001)
        assertEquals(290000 * 8.0, s.peakBps!!, 0.001)
        assertEquals(8, s.retx)
        assertEquals(41.2, s.rttMeanMs!!, 0.001)
        assertEquals(0.0, s.stallS!!, 0.0)
        assertEquals(2290000.0, run.serverBps!!, 0.001)
    }

    @Test
    fun `complete DL reverse test has no retransmit or rtt fields`() {
        val s = parse("dl_ok.jsonl").summarize()
        assertEquals(3, s.nIv)
        assertEquals((1250000.0 + 1310000 + 1290000) * 8 / 3, s.bps!!, 0.001)
        assertNull(s.retx)
        assertNull(s.rttMeanMs)
    }

    @Test
    fun `output cut mid-line keeps the completed intervals`() {
        val run = parse("ul_truncated_midline.jsonl")
        assertFalse(run.ended)
        assertEquals(1, run.malformedLines)
        val s = run.summarize()
        assertEquals(2, s.nIv)
        assertEquals(400000L, s.bytes)
    }

    @Test
    fun `missing end event with zero-byte seconds is a stall`() {
        val run = parse("ul_no_end_stall.jsonl")
        assertFalse(run.ended)
        val s = run.summarize()
        assertEquals(3, s.nIv)
        assertEquals(2.0, s.stallS!!, 0.0)
        assertEquals(250000 * 8.0 / 3, s.bps!!, 0.001)
    }

    @Test
    fun `error event after an interval keeps the interval and the message`() {
        val run = parse("dl_error_mid.jsonl")
        assertTrue(run.started)
        assertNotNull(run.error)
        assertTrue(run.error!!.contains("Connection timed out"))
        assertEquals(1, run.summarize().nIv)
    }

    @Test
    fun `empty output from a hang parses to nothing without throwing`() {
        val run = parse("empty_hang.jsonl")
        assertFalse(run.started)
        val s = run.summarize()
        assertEquals(0, s.nIv)
        assertNull(s.bytes)
        assertNull(s.bps)
        assertEquals(0.0, s.durS, 0.0)
    }

    @Test
    fun `connect errors arrive before any start event`() {
        for (name in listOf("server_busy.jsonl", "connect_refused.jsonl", "connect_timeout.jsonl")) {
            val run = parse(name)
            assertFalse(name, run.started)
            assertNotNull(name, run.error)
        }
    }

    @Test
    fun `non-JSON lines are counted and skipped`() {
        val run = parse("ul_noise_line.jsonl")
        assertEquals(1, run.malformedLines)
        assertEquals(1, run.summarize().nIv)
    }

    @Test
    fun `feed reports each event for the live display`() {
        val p = IperfStreamParser()
        val events = File(dir, "ul_ok.jsonl").readLines().mapNotNull { p.feed(it) }
        assertTrue(events.first() is StreamEvent.Started)
        assertEquals(5, events.count { it is StreamEvent.Interval })
        assertTrue(events.last() is StreamEvent.Ended)
    }

    @Test
    fun `a short trailing interval does not inflate the peak or count as a stall`() {
        val s = parse("ul_trailing_sliver.jsonl").summarize()
        assertEquals(4, s.nIv)
        assertEquals(290000 * 8.0, s.peakBps!!, 0.001)
        assertEquals((288000.0 + 290000 + 286000 + 289500 + 12000) * 8 / 4.03, s.bps!!, 0.001)
        val zero = parse("ul_trailing_zero_sliver.jsonl").summarize()
        assertEquals(0.0, zero.stallS!!, 0.0)
    }

    @Test
    fun `a text-mode server's receiver rate is read from server_output_text (real capture)`() {
        val run = parse("ul_real_text_server.jsonl")
        assertTrue(run.ended)
        assertEquals(18.9e6, run.serverBps!!, 1.0)
        assertEquals(2, run.summarize().nIv) // 2 measured seconds after the omitted one
    }
}
