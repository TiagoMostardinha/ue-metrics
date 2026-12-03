package pt.ulr.probe.core.radio

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import pt.ulr.probe.core.outcome.Service
import pt.ulr.probe.core.run.GpsFix
import pt.ulr.probe.core.run.RadioReading
import pt.ulr.probe.core.schema.EventKind

/** One change worth an `event` record. */
data class DetectedEvent(val kind: EventKind, val detail: JsonObject?)

/**
 * Compares each 1 Hz sample with the previous one and reports changes: cell lost/found/changed,
 * radio technology, cellular IP, Wi-Fi coming up, GPS lost/found. Unknown readings (all null)
 * are ignored so a slow radio read never looks like a lost cell.
 */
class EventDetector(private val gpsLostAfterMs: Long = 5_000) {
    private var lastPci: Int? = null
    private var lastNci: String? = null
    private var hadCell: Boolean? = null
    private var lastRat: String? = null
    private var lastIp: String? = null
    private var wifiWasDefault: Boolean? = null
    private var hadGps: Boolean? = null

    fun onSample(r: RadioReading, gps: GpsFix?): List<DetectedEvent> = buildList {
        val f = r.fields
        val known = r.check.service != Service.UNKNOWN || f.pci != null
        // A cell is lost only on a positive no-service reading; a missing PCI while in service is
        // just a failed cell-info read and is treated as unknown.
        val hasCell: Boolean? = when {
            r.check.positivelyNoService -> false
            f.pci != null -> true
            else -> null
        }
        if (known) {
            when {
                hadCell == true && hasCell == false -> add(ev(EventKind.CELL_LOST, "last_pci" to lastPci, "last_nci" to lastNci))
                hadCell == false && hasCell == true -> add(ev(EventKind.CELL_FOUND, "pci" to f.pci, "nci" to f.nci))
                hadCell == true && hasCell == true && (f.pci != lastPci || (f.nci != null && lastNci != null && f.nci != lastNci)) ->
                    add(ev(EventKind.CELL_CHANGE, "from_pci" to lastPci, "to_pci" to f.pci, "from_nci" to lastNci, "to_nci" to f.nci))
            }
            if (hasCell != null) hadCell = hasCell
            if (hasCell == true) {
                lastPci = f.pci
                lastNci = f.nci ?: lastNci
            }
            if (f.rat != null) {
                if (lastRat != null && f.rat != lastRat) add(ev(EventKind.RAT_CHANGE, "from" to lastRat, "to" to f.rat))
                lastRat = f.rat
            }
        }
        val ip = r.check.cellIp
        if (ip != null || known) {
            if (lastIp != null && ip != lastIp) add(ev(EventKind.IP_CHANGE, "from" to lastIp, "to" to ip))
            lastIp = ip
        }
        r.check.wifiDefault?.let { wifi ->
            if (wifi && wifiWasDefault == false) add(ev(EventKind.WIFI_ON))
            wifiWasDefault = wifi
        }
        val hasGps = gps != null && (gps.ageMs ?: Long.MAX_VALUE) <= gpsLostAfterMs
        when {
            hadGps == true && !hasGps -> add(ev(EventKind.GPS_LOST, "age_ms" to gps?.ageMs))
            hadGps != true && hasGps -> add(ev(EventKind.GPS_FOUND, "acc_m" to gps?.accM))
        }
        hadGps = hasGps
    }

    private fun ev(kind: EventKind, vararg pairs: Pair<String, Any?>): DetectedEvent {
        val detail = pairs.filter { it.second != null }.associate { (k, v) ->
            k to when (v) {
                is Number -> JsonPrimitive(v)
                is Boolean -> JsonPrimitive(v)
                else -> JsonPrimitive(v.toString())
            }
        }
        return DetectedEvent(kind, if (detail.isEmpty()) null else JsonObject(detail))
    }
}
