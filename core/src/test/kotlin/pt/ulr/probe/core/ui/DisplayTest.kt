package pt.ulr.probe.core.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import pt.ulr.probe.core.path.NetworkPolicy
import pt.ulr.probe.core.schema.TestSettings

/** US-009: live-screen formatting and settings validation. */
class DisplayTest {
    @Test
    fun `values are formatted for the live screen`() {
        assertEquals("2.29 Mbps", Display.mbps(2_290_000.0))
        assertEquals("–", Display.mbps(null))
        assertEquals("-108 dBm", Display.dbm(-108.0))
        assertEquals("now", Display.age(300))
        assertEquals("4 s ago", Display.age(4_200))
        assertEquals("2 min ago", Display.age(150_000))
        assertEquals("no data", Display.age(null))
        assertEquals("1.5 MB", Display.bytes(1_572_864))
        assertEquals(5e6, Display.gaugeMaxBps(0.0), 0.0)
        assertEquals(25e6, Display.gaugeMaxBps(12e6), 0.0)
        assertEquals(1000e6, Display.gaugeMaxBps(1000e6), 0.0)
        assertEquals(3600e6, Display.gaugeMaxBps(3000e6), 1.0)
        assertEquals(2, Display.rsrpLevel(-80.0))
        assertEquals(0, Display.rsrpLevel(-115.0))
    }

    private val good = SettingsForm.from(TestSettings(server = "10.45.0.1"), "ue01", NetworkPolicy("00101", requireNr = true))

    @Test
    fun `defaults round-trip through the form`() {
        val p = good.parse().getOrThrow()
        assertEquals(TestSettings(server = "10.45.0.1"), p.settings)
        assertEquals("ue01", p.dev)
        assertEquals("00101", p.plmn)
    }

    @Test
    fun `an empty PLMN turns the network check off`() =
        assertEquals("", good.copy(plmn = " ").parse().getOrThrow().plmn)

    @Test
    fun `bad values are all reported at once`() {
        val e = good.copy(ulS = "0", streams = "x", dev = "UE 01", plmn = "26", ulPort = "5201").parse()
            .exceptionOrNull()!!.message!!
        assertTrue(e, "UL seconds" in e && "Streams" in e && "Device id" in e && "PLMN" in e && "ports must differ" in e)
    }
}
