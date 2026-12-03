package pt.ulr.probe.core

import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** Wall and monotonic time, injectable so logic can be tested with a fake clock. */
interface Clock {
    /** Wall-clock time in epoch milliseconds (may jump with NTP). */
    fun wallMs(): Long

    /** Monotonic milliseconds since boot (Android: `SystemClock.elapsedRealtime()`). */
    fun monoMs(): Long
}

private val ISO_MS: DateTimeFormatter =
    DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC)

/** Formats epoch milliseconds as the schema's `ts` (UTC, millisecond precision). */
fun isoUtc(epochMs: Long): String = ISO_MS.format(Instant.ofEpochMilli(epochMs))
