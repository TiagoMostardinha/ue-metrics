package pt.ulr.probe.core.path

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** US-005: choosing the bind address and deciding whether a run may start. */
class PathRulesTest {
    private val ready = PreflightFacts(
        wifiConnected = false, cellIp = "10.45.0.7", nrRegistered = true, plmn = "00101",
        gpsFixAgeMs = 800, serverReachable = true, batteryPct = 80, charging = false, thermalSevere = false,
    )

    @Test
    fun `the first usable IPv4 of the cellular link is chosen`() {
        assertEquals("10.45.0.7", pickCellIpv4(listOf("fe80::1/64", "/10.45.0.7/16", "2001:db8::2/64")))
        assertEquals("10.45.0.8", pickCellIpv4(listOf("169.254.3.1", "127.0.0.1", "10.45.0.8")))
        assertNull(pickCellIpv4(listOf("fe80::1", "2001:db8::7")))
        assertNull(pickCellIpv4(listOf("10.45.0", "999.1.1.1")))
    }

    @Test
    fun `a healthy phone has no blockers or warnings`() {
        assertTrue(PreflightRules.blockers(ready, "00101").isEmpty())
        assertTrue(PreflightRules.warnings(ready).isEmpty())
    }

    @Test
    fun `wifi on blocks the run and is listed first`() {
        val b = PreflightRules.blockers(ready.copy(wifiConnected = true, cellIp = null), "00101")
        assertEquals(2, b.size)
        assertTrue(b.first().startsWith("Wi-Fi is connected"))
    }

    @Test
    fun `unknown NR registration blocks the run`() =
        assertEquals(listOf("Not registered on 5G NR"), PreflightRules.blockers(ready.copy(nrRegistered = null), "00101"))

    @Test
    fun `wrong network, no server, overheating and low battery all block`() {
        val b = PreflightRules.blockers(
            ready.copy(plmn = "26801", serverReachable = false, thermalSevere = true, batteryPct = 10), "00101")
        assertEquals(4, b.size)
    }

    @Test
    fun `low battery while charging is fine`() =
        assertTrue(PreflightRules.blockers(ready.copy(batteryPct = 10, charging = true), "00101").isEmpty())

    @Test
    fun `a missing or old GPS fix only warns`() {
        assertTrue(PreflightRules.blockers(ready.copy(gpsFixAgeMs = null), "00101").isEmpty())
        assertEquals(listOf("No GPS fix yet"), PreflightRules.warnings(ready.copy(gpsFixAgeMs = null)))
        assertEquals(listOf("GPS fix is 20 s old"), PreflightRules.warnings(ready.copy(gpsFixAgeMs = 20_000)))
    }
}
