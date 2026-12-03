package pt.ulr.probe.core.radio

/**
 * Valid ranges from 3GPP TS 38.133 / the Android API. Android reports "unavailable" as
 * `Int.MAX_VALUE` (CellInfo.UNAVAILABLE) or other out-of-range values; those become null
 * so they are never written as if they were measurements.
 */
object RadioRanges {
    val SS_RSRP = -156..-31
    val SS_RSRQ = -43..20
    val SS_SINR = -23..40
    val PCI = 0..1007
    val NRARFCN = 0..3_279_165
    val BAND = 1..1024
}

fun Int.inRangeOrNull(range: IntRange): Int? = takeIf { it in range }

fun Long.nciOrNull(): String? = takeIf { it in 0..0xFFFFFFFFFL }?.let { "0x" + it.toString(16).uppercase() }

/** PLMN as MCC+MNC (e.g. "00101"), or null if either part is missing. */
fun plmnOf(mcc: String?, mnc: String?): String? =
    if (mcc.isNullOrBlank() || mnc.isNullOrBlank()) null else mcc + mnc
