package pt.ulr.probe.core.path

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** US-005: choosing the bind address and deciding whether a run may start. */
class PathRulesTest {
    private val strict = NetworkPolicy("00101", requireNr = true)
    private val ready = PreflightFacts(
        wifiConnected = false, cellIp = "10.45.0.7", inService = true, nrRegistered = true, plmn = "00101",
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
        assertTrue(PreflightRules.blockers(ready, strict).isEmpty())
        assertTrue(PreflightRules.warnings(ready).isEmpty())
    }

    @Test
    fun `wifi on blocks the run and is listed first`() {
        val b = PreflightRules.blockers(ready.copy(wifiConnected = true, cellIp = null), strict)
        assertEquals(2, b.size)
        assertTrue(b.first().startsWith("Wi-Fi is connected"))
    }

    @Test
    fun `unknown NR registration blocks a run that requires NR`() =
        assertTrue(PreflightRules.blockers(ready.copy(nrRegistered = null), strict).single().startsWith("Not on 5G NR"))

    @Test
    fun `a personal SIM on LTE is fine when any network is allowed`() =
        assertTrue(PreflightRules.blockers(ready.copy(nrRegistered = false, plmn = "26801"), NetworkPolicy.ANY).isEmpty())

    @Test
    fun `no service blocks the run whatever the policy`() =
        assertTrue(PreflightRules.blockers(ready.copy(inService = false, cellIp = null), NetworkPolicy.ANY)
            .single().startsWith("No mobile service"))

    @Test
    fun `wrong network, overheating and low battery all block`() {
        val b = PreflightRules.blockers(ready.copy(plmn = "26801", thermalSevere = true, batteryPct = 10), strict)
        assertEquals(3, b.size)
    }

    @Test
    fun `a server that ignores ping only warns`() {
        val f = ready.copy(serverReachable = false)
        assertTrue(PreflightRules.blockers(f, strict).isEmpty())
        assertTrue(PreflightRules.warnings(f).single().startsWith("iperf3 server does not answer ping"))
    }

    @Test
    fun `low battery while charging is fine`() =
        assertTrue(PreflightRules.blockers(ready.copy(batteryPct = 10, charging = true), strict).isEmpty())

    @Test
    fun `a missing or old GPS fix only warns`() {
        assertTrue(PreflightRules.blockers(ready.copy(gpsFixAgeMs = null), strict).isEmpty())
        assertEquals(listOf("No GPS fix yet"), PreflightRules.warnings(ready.copy(gpsFixAgeMs = null)))
        assertEquals(listOf("GPS fix is 20 s old"), PreflightRules.warnings(ready.copy(gpsFixAgeMs = 20_000)))
    }
}
