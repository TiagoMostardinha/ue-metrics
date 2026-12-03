package pt.ulr.probe.core.run

import pt.ulr.probe.core.outcome.RadioCheck
import pt.ulr.probe.core.schema.GpsSnapshot
import pt.ulr.probe.core.schema.Radio
import pt.ulr.probe.core.schema.RfSnapshot

/*
 * Interfaces the Android app implements. Everything behind them touches the platform;
 * everything in front of them is plain Kotlin and runs in JVM tests with fakes.
 */

/** One radio reading: what the test logic needs plus what the 1 Hz record stores. */
data class RadioReading(
    val check: RadioCheck,
    val rf: RfSnapshot,
    /** Full reading for the `radio` record; the envelope fields are filled by the journal. */
    val fields: RadioFields,
)

data class RadioFields(
    val rat: String?,
    val dataState: String?,
    val plmn: String?,
    val pci: Int?,
    val nci: String?,
    val nrarfcn: Int?,
    val band: Int?,
    val ssRsrp: Double?,
    val ssRsrq: Double?,
    val ssSinr: Double?,
    val ageMs: Long?,
)

fun RadioFields.toRecord(dev: String, runId: String, seq: Long, ts: String, monoMs: Long, bootId: String) =
    Radio(dev = dev, runId = runId, seq = seq, ts = ts, monoMs = monoMs, bootId = bootId, rat = rat,
        dataState = dataState, plmn = plmn, pci = pci, nci = nci, nrarfcn = nrarfcn, band = band,
        ssRsrp = ssRsrp, ssRsrq = ssRsrq, ssSinr = ssSinr, ageMs = ageMs)

interface RadioSource {
    /** Latest reading. May suspend (e.g. requesting a cell-info update); callers apply a timeout. */
    suspend fun read(): RadioReading
}

data class GpsFix(
    val lat: Double?,
    val lon: Double?,
    val accM: Double?,
    val altM: Double?,
    val spdMps: Double?,
    val brgDeg: Double?,
    val provider: String?,
    val ageMs: Long?,
    val gpsTimeOffsetMs: Long?,
    /** Satellites used in the last fix, and visible (from GnssStatus). */
    val satsUsed: Int? = null,
    val satsVisible: Int? = null,
) {
    fun snapshot() = GpsSnapshot(lat, lon, accM, ageMs)
}

interface GpsSource {
    /** Latest fix, or null if there has never been one. Must not block. */
    fun latest(): GpsFix?
}

/** Byte counters of the cellular interface, used to prove test traffic went over 5G. */
interface MobileCounters {
    fun txBytes(): Long?
    fun rxBytes(): Long?
}

/** How the iperf3 process ended. */
data class ExecResult(
    val exitCode: Int?,
    /** The binary could not be started. */
    val execError: String? = null,
    /** Killed because it ran past its hard limit or printed nothing for too long. */
    val timedOut: Boolean = false,
)

interface IperfRunner {
    /**
     * Runs iperf3 with [args], calling [onLine] for every stdout line as it arrives.
     * Must kill the process after [hardLimitMs], or after [silenceLimitMs] without a line.
     */
    suspend fun run(args: List<String>, hardLimitMs: Long, silenceLimitMs: Long, onLine: (String) -> Unit): ExecResult
}

/** Checks that must pass before a run starts; each failure is shown to the user. */
interface Preflight {
    suspend fun check(): List<String>
}

interface DeviceInfoSource {
    fun model(): String?
    fun android(): String?
    fun app(): String?
    fun iperfVersion(): String?
    fun rooted(): Boolean?
    fun bootId(): String
}

/** Conditions that make the scheduler skip a slot instead of testing. */
interface SkipPolicy {
    /** A reason to skip the next slot (e.g. "thermal_severe", "storage_low"), or null. */
    fun skipReason(): String?

    /** Whether the phone is thermally throttling (sets the `thermal` flag). */
    fun thermalThrottling(): Boolean
}

object NoSkip : SkipPolicy {
    override fun skipReason(): String? = null
    override fun thermalThrottling() = false
}
