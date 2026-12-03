package pt.ulr.probe.core.iperf

/** Throughput summary of one test, over the non-omitted intervals only. */
data class TestSummary(
    val nIv: Int,
    val bytes: Long?,
    /** Mean bits/s over the measured (non-omitted) seconds; the sustained maximum. */
    val bps: Double?,
    /** Best single measured second. */
    val peakBps: Double?,
    val retx: Int?,
    val rttMeanMs: Double?,
    /** Seconds of measured intervals that moved zero bytes. */
    val stallS: Double?,
    /** Elapsed test time covered by intervals, including omitted ones. */
    val durS: Double,
)

/**
 * Intervals shorter than this (the sliver iperf3 can report at the very end of a test) still
 * count toward bytes and the mean rate, but not toward the peak, stall time or interval count.
 */
const val MIN_FULL_INTERVAL_S = 0.5

fun IperfRun.summarize(): TestSummary {
    val measured = intervals.filter { !it.omitted }
    val durS = intervals.maxOfOrNull { it.endS } ?: 0.0
    if (measured.isEmpty()) {
        return TestSummary(0, null, null, null, null, null, null, durS)
    }
    val full = measured.filter { it.seconds >= MIN_FULL_INTERVAL_S }
    val bytes = measured.sumOf { it.bytes }
    val seconds = measured.sumOf { it.seconds }
    val retx = measured.mapNotNull { it.retx }.takeIf { it.isNotEmpty() }?.sum()
    val rtts = measured.mapNotNull { it.rttMs }
    return TestSummary(
        nIv = full.size,
        bytes = bytes,
        bps = if (seconds > 0) bytes * 8.0 / seconds else null,
        peakBps = full.maxOfOrNull { it.bps },
        retx = retx,
        rttMeanMs = rtts.takeIf { it.isNotEmpty() }?.average(),
        stallS = full.filter { it.bytes == 0L }.sumOf { it.seconds },
        durS = durS,
    )
}
