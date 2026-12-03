package pt.ulr.probe.core.outcome

import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import pt.ulr.probe.core.iperf.IperfRun
import pt.ulr.probe.core.iperf.IperfStreamParser
import pt.ulr.probe.core.iperf.summarize
import pt.ulr.probe.core.path.NetworkPolicy
import pt.ulr.probe.core.schema.Outcome
import java.io.File

/** US-002: one table-driven case per outcome code, plus cases where two codes compete. */
class OutcomeMapperTest {
    private val dir = File(System.getProperty("repoRoot"), "fixtures/iperf")
    private val plmn = "00101"
    private val policy = NetworkPolicy(plmn, requireNr = true)
    private val nr = RadioCheck(Service.IN_SERVICE, "NR_SA", plmn, "10.45.0.7", wifiDefault = false)
    private val lost = RadioCheck(Service.OUT_OF_SERVICE, null, null, null, wifiDefault = false)
    private val unknown = RadioCheck(Service.UNKNOWN, null, null, null, wifiDefault = null)

    private fun fixture(name: String): IperfRun = IperfStreamParser.parseAll(File(dir, name).readText())

    private fun after(
        name: String,
        pre: RadioCheck = nr,
        post: RadioCheck = nr,
        exec: ExecInfo = ExecInfo(exitCode = 0),
        target: Int = 4,
        mobile: Long? = null,
    ): Decision {
        val run = fixture(name)
        val summary = run.summarize()
        return OutcomeMapper.afterTest(pre, post, policy, exec, run, summary, target, mobile ?: (summary.bytes ?: 0) * 105 / 100)
            .also { covered += it.outcome }
    }

    private fun before(skip: String? = null, pre: RadioCheck): Decision? =
        OutcomeMapper.beforeTest(skip, pre, policy).also { it?.let { d -> covered += d.outcome } }

    @Test fun `complete test is OK`() = assertEquals(Outcome.OK, after("ul_ok.jsonl").outcome)

    @Test fun `complete test with a zero-byte trailing sliver is still OK`() =
        assertEquals(Outcome.OK, after("ul_trailing_zero_sliver.jsonl").outcome)

    @Test fun `complete DL test is OK`() = assertEquals(Outcome.OK, after("dl_ok.jsonl", target = 3).outcome)

    @Test fun `skip reason wins over everything`() =
        assertEquals(Outcome.SKIPPED, before("thermal_severe", lost)!!.outcome)

    @Test fun `wifi as default network is PATH_WRONG before the test`() {
        val d = before(pre = nr.copy(wifiDefault = true))!!
        assertEquals(Outcome.PATH_WRONG, d.outcome)
        assertEquals("wifi_default", d.pathDetail)
    }

    @Test fun `LTE fallback is PATH_WRONG not COV_NO_SERVICE`() =
        assertEquals(Outcome.PATH_WRONG, before(pre = nr.copy(rat = "LTE"))!!.outcome)

    @Test fun `wrong PLMN is PATH_WRONG`() =
        assertEquals(Outcome.PATH_WRONG, before(pre = nr.copy(plmn = "26801"))!!.outcome)

    @Test fun `positive out-of-service reading is COV_NO_SERVICE`() =
        assertEquals(Outcome.COV_NO_SERVICE, before(pre = lost)!!.outcome)

    @Test fun `missing radio reading never means no service`() = assertNull(before(pre = unknown))

    @Test fun `healthy radio runs the test`() = assertNull(before(pre = nr))

    @Test fun `mobile bytes far below iperf bytes is PATH_WRONG`() {
        val d = after("ul_ok.jsonl", mobile = 1000)
        assertEquals(Outcome.PATH_WRONG, d.outcome)
    }

    @Test fun `cell IP change during a test is PATH_WRONG`() =
        assertEquals(Outcome.PATH_WRONG, after("ul_ok.jsonl", post = nr.copy(cellIp = "10.45.0.99")).outcome)

    @Test fun `partial data then coverage lost is COV_DROP`() =
        assertEquals(Outcome.COV_DROP, after("ul_truncated_midline.jsonl", post = lost).outcome)

    @Test fun `no data and coverage lost beats a server error`() =
        assertEquals(Outcome.COV_DROP, after("connect_refused.jsonl", post = lost).outcome)

    @Test fun `partial data with radio still up is OK_PARTIAL`() =
        assertEquals(Outcome.OK_PARTIAL, after("ul_truncated_midline.jsonl").outcome)

    @Test fun `stalled seconds make a test OK_PARTIAL`() =
        assertEquals(Outcome.OK_PARTIAL, after("ul_no_end_stall.jsonl", target = 3).outcome)

    @Test fun `server busy is SRV_FAULT`() {
        val d = after("server_busy.jsonl")
        assertEquals(Outcome.SRV_FAULT, d.outcome)
        assertEquals("busy", d.detail)
    }

    @Test fun `connection refused is SRV_FAULT`() =
        assertEquals(Outcome.SRV_FAULT, after("connect_refused.jsonl").outcome)

    @Test fun `connect timeout with radio up is NET_NO_DATA`() =
        assertEquals(Outcome.NET_NO_DATA, after("connect_timeout.jsonl").outcome)

    @Test fun `watchdog kill with no output is TEST_TIMEOUT`() =
        assertEquals(Outcome.TEST_TIMEOUT, after("empty_hang.jsonl", exec = ExecInfo(timedOut = true)).outcome)

    @Test fun `binary that cannot start is TEST_ERROR`() {
        val d = after("empty_hang.jsonl", exec = ExecInfo(execError = "No such file: libiperf3.so"))
        assertEquals(Outcome.TEST_ERROR, d.outcome)
        assertEquals("No such file: libiperf3.so", d.errorDetail)
    }

    @Test fun `no output and no timeout is TEST_ERROR`() =
        assertEquals(Outcome.TEST_ERROR, after("empty_hang.jsonl", exec = ExecInfo(exitCode = 1)).outcome)

    @Test fun `falling back to LTE during a failed test is a coverage drop`() {
        val d = after("connect_timeout.jsonl", post = nr.copy(rat = "LTE", plmn = "26801", cellIp = "100.64.1.2"))
        assertEquals(Outcome.COV_DROP, d.outcome)
        assertEquals("post_rat=LTE", d.detail)
    }

    @Test fun `moving to another PLMN during a failed test is a coverage drop`() =
        assertEquals(Outcome.COV_DROP, after("connect_timeout.jsonl", post = nr.copy(plmn = "26801")).outcome)

    @Test fun `with any network allowed, LTE on another PLMN runs and passes`() {
        assertNull(OutcomeMapper.beforeTest(null, nr.copy(rat = "LTE", plmn = "26801"), NetworkPolicy.ANY))
        val run = fixture("ul_ok.jsonl")
        val s = run.summarize()
        val d = OutcomeMapper.afterTest(nr.copy(rat = "LTE", plmn = "26801"), nr.copy(rat = "LTE", plmn = "26801"),
            NetworkPolicy.ANY, ExecInfo(exitCode = 0), run, s, 4, s.bytes)
        assertEquals(Outcome.OK, d.outcome)
    }

    @Test fun `Wi-Fi is still a wrong path when any network is allowed`() =
        assertEquals(Outcome.PATH_WRONG, OutcomeMapper.beforeTest(null, nr.copy(wifiDefault = true), NetworkPolicy.ANY)!!.outcome)

    @Test fun `unknown post reading does not turn a failure into a coverage drop`() =
        assertEquals(Outcome.NET_NO_DATA, after("connect_timeout.jsonl", post = unknown).outcome)

    companion object {
        private val covered = mutableSetOf<Outcome>()

        /** Meta-test: every outcome code must be produced by at least one case above. */
        @AfterClass @JvmStatic
        fun everyOutcomeHasACase() {
            val missing = Outcome.entries.toSet() - covered
            assertEquals("outcome codes without a test case: $missing", emptySet<Outcome>(), missing)
        }
    }
}
