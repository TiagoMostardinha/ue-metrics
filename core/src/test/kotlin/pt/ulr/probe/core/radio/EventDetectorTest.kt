package pt.ulr.probe.core.radio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pt.ulr.probe.core.outcome.RadioCheck
import pt.ulr.probe.core.outcome.Service
import pt.ulr.probe.core.run.GpsFix
import pt.ulr.probe.core.run.RadioFields
import pt.ulr.probe.core.run.RadioReading
import pt.ulr.probe.core.schema.EventKind
import pt.ulr.probe.core.schema.RfSnapshot

/** US-006: events derived from consecutive 1 Hz samples, and radio value sanitising. */
class EventDetectorTest {
    private fun reading(
        pci: Int? = 1, nci: String? = "0x66C000001", rat: String? = "NR_SA", ip: String? = "10.45.0.7",
        service: Service = Service.IN_SERVICE, wifi: Boolean? = false,
    ) = RadioReading(
        RadioCheck(service, rat, "00101", ip, wifi),
        RfSnapshot(pci, -100.0, 5.0, 100),
        RadioFields(rat, "CONNECTED", "00101", pci, nci, 650016, 78, -100.0, -11.0, 5.0, 100),
    )
    private val unknown = RadioReading(
        RadioCheck(Service.UNKNOWN, null, null, null, null), RfSnapshot(null, null, null, null),
        RadioFields(null, null, null, null, null, null, null, null, null, null, null),
    )
    private val fix = GpsFix(41.0, -8.0, 4.0, null, null, null, "gps", 200, null)

    @Test
    fun `steady samples produce only the initial GPS found event`() {
        val d = EventDetector()
        assertEquals(listOf(EventKind.GPS_FOUND), d.onSample(reading(), fix).map { it.kind })
        repeat(5) { assertTrue(d.onSample(reading(), fix).isEmpty()) }
    }

    @Test
    fun `losing and finding the cell, and a PCI change, are reported`() {
        val d = EventDetector()
        d.onSample(reading(), fix)
        val lost = d.onSample(reading(pci = null, nci = null, rat = null, ip = null, service = Service.OUT_OF_SERVICE), fix)
        assertEquals(listOf(EventKind.CELL_LOST, EventKind.IP_CHANGE), lost.map { it.kind })
        assertEquals("1", lost.first().detail!!["last_pci"].toString())
        assertEquals(EventKind.CELL_FOUND, d.onSample(reading(pci = 2), fix).first().kind)
        assertEquals(EventKind.CELL_CHANGE, d.onSample(reading(pci = 3), fix).single().kind)
    }

    @Test
    fun `an unknown reading never looks like a lost cell`() {
        val d = EventDetector()
        d.onSample(reading(), fix)
        assertTrue(d.onSample(unknown, fix).isEmpty())
        assertTrue(d.onSample(reading(), fix).isEmpty())
    }

    @Test
    fun `a missing PCI while in service is not a lost cell`() {
        val d = EventDetector()
        d.onSample(reading(), fix)
        assertTrue(d.onSample(reading(pci = null, nci = null), fix).isEmpty())
        assertTrue(d.onSample(reading(), fix).isEmpty())
    }

    @Test
    fun `RAT change, Wi-Fi coming up and GPS loss are reported`() {
        val d = EventDetector()
        d.onSample(reading(), fix)
        assertEquals(listOf(EventKind.RAT_CHANGE), d.onSample(reading(rat = "LTE"), fix).map { it.kind })
        assertEquals(listOf(EventKind.WIFI_ON), d.onSample(reading(rat = "LTE", wifi = true), fix).map { it.kind })
        assertEquals(listOf(EventKind.GPS_LOST), d.onSample(reading(rat = "LTE", wifi = true), fix.copy(ageMs = 9_000)).map { it.kind })
    }

    @Test
    fun `out-of-range radio values become null`() {
        assertNull(Int.MAX_VALUE.inRangeOrNull(RadioRanges.SS_RSRP))
        assertEquals(-110, (-110).inRangeOrNull(RadioRanges.SS_RSRP))
        assertNull(1008.inRangeOrNull(RadioRanges.PCI))
        assertEquals("0x66C000001", 0x66C000001L.nciOrNull())
        assertNull(Long.MAX_VALUE.nciOrNull())
        assertEquals("00101", plmnOf("001", "01"))
        assertNull(plmnOf("001", null))
    }
}
