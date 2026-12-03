package pt.ulr.probe.core.schema

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/**
 * One line of a run's `phone.jsonl` (schema v1). The file is written while walking and copied off the phone with `adb pull` after the run.
 *
 * Every record carries the same envelope. `seq` is gap-free per run and is assigned by the
 * journal writer. `null` means "unknown"; `0` means a measured zero. Sentinel values such as
 * `Int.MAX_VALUE` are never written.
 */
@Serializable
sealed interface Record {
    val v: Int
    val dev: String
    val runId: String
    val seq: Long
    val ts: String
    val monoMs: Long
    val bootId: String
}

@Serializable
enum class Direction {
    @SerialName("ul") UL,
    @SerialName("dl") DL,
}

/** One code per test slot; the first matching code in this declaration order wins. */
@Serializable
enum class Outcome {
    PATH_WRONG,
    COV_NO_SERVICE,
    COV_DROP,
    SRV_FAULT,
    NET_NO_DATA,
    TEST_TIMEOUT,
    TEST_ERROR,
    OK_PARTIAL,
    OK,
    SKIPPED,
}

/** All flags are required on the wire; use [Flags.NONE] as the starting value in code. */
@Serializable
data class Flags(
    @SerialName("rlf_recovered") val rlfRecovered: Boolean,
    @SerialName("radio_stale") val radioStale: Boolean,
    @SerialName("gps_stale") val gpsStale: Boolean,
    @SerialName("cell_change") val cellChange: Boolean,
    @SerialName("clock_jump") val clockJump: Boolean,
    val thermal: Boolean,
) {
    companion object {
        val NONE = Flags(
            rlfRecovered = false, radioStale = false, gpsStale = false, cellChange = false,
            clockJump = false, thermal = false,
        )
    }
}

/** Test parameters in effect for a run; copied into `run_start` so runs stay comparable. */
@Serializable
data class TestSettings(
    val server: String,
    @SerialName("dl_port") val dlPort: Int = 5201,
    @SerialName("ul_port") val ulPort: Int = 5202,
    @SerialName("ul_s") val ulS: Int = 4,
    @SerialName("dl_s") val dlS: Int = 3,
    @SerialName("omit_s") val omitS: Int = 1,
    val streams: Int = 1,
    @SerialName("gap_ms") val gapMs: Long = 500,
    val cc: String = "cubic",
)

@Serializable
data class DeviceInfo(
    val model: String?,
    val android: String?,
    val app: String?,
    val iperf: String?,
    val rooted: Boolean?,
)

@Serializable
data class PathSnapshot(
    val wifi: String?,
    val rat: String?,
    val plmn: String?,
    @SerialName("cell_ip") val cellIp: String?,
)

@Serializable
data class RfSnapshot(
    val pci: Int?,
    @SerialName("ss_rsrp") val ssRsrp: Double?,
    @SerialName("ss_sinr") val ssSinr: Double?,
    @SerialName("age_ms") val ageMs: Long?,
)

@Serializable
data class GpsSnapshot(
    val lat: Double?,
    val lon: Double?,
    @SerialName("acc_m") val accM: Double?,
    @SerialName("age_ms") val ageMs: Long?,
)

/** Evidence that the test traffic used the 5G cell. */
@Serializable
data class TestPath(
    @SerialName("cell_ip") val cellIp: String?,
    @SerialName("mobile_tx_bytes") val mobileTxBytes: Long?,
    @SerialName("mobile_rx_bytes") val mobileRxBytes: Long?,
    val rat: String?,
)

@Serializable
@SerialName("run_start")
data class RunStart(
    override val v: Int = 1,
    override val dev: String,
    @SerialName("run_id") override val runId: String,
    override val seq: Long,
    override val ts: String,
    @SerialName("mono_ms") override val monoMs: Long,
    @SerialName("boot_id") override val bootId: String,
    val label: String?,
    val settings: TestSettings,
    val device: DeviceInfo,
    val path: PathSnapshot,
) : Record

/** One iperf3 reporting interval (normally 1 s). */
@Serializable
@SerialName("iv")
data class Interval(
    override val v: Int = 1,
    override val dev: String,
    @SerialName("run_id") override val runId: String,
    override val seq: Long,
    override val ts: String,
    @SerialName("mono_ms") override val monoMs: Long,
    @SerialName("boot_id") override val bootId: String,
    @SerialName("test_id") val testId: String,
    val dir: Direction,
    val i: Int,
    @SerialName("start_s") val startS: Double,
    @SerialName("end_s") val endS: Double,
    val omitted: Boolean,
    val bytes: Long,
    val bps: Double,
    val retx: Int?,
    val cwnd: Long?,
    @SerialName("rtt_ms") val rttMs: Double?,
) : Record

/** Summary of one test slot. Written exactly once per scheduled slot, whatever happened. */
@Serializable
@SerialName("test")
data class TestResult(
    override val v: Int = 1,
    override val dev: String,
    @SerialName("run_id") override val runId: String,
    override val seq: Long,
    override val ts: String,
    @SerialName("mono_ms") override val monoMs: Long,
    @SerialName("boot_id") override val bootId: String,
    @SerialName("test_id") val testId: String,
    val dir: Direction,
    val port: Int,
    @SerialName("t_start") val tStart: String,
    @SerialName("mono_start_ms") val monoStartMs: Long,
    @SerialName("dur_s") val durS: Double,
    @SerialName("target_s") val targetS: Int,
    @SerialName("n_iv") val nIv: Int,
    val bps: Double?,
    @SerialName("peak_bps") val peakBps: Double?,
    @SerialName("server_bps") val serverBps: Double?,
    val bytes: Long?,
    val retx: Int?,
    @SerialName("rtt_mean_ms") val rttMeanMs: Double?,
    @SerialName("stall_s") val stallS: Double?,
    val outcome: Outcome,
    @SerialName("outcome_detail") val outcomeDetail: String?,
    @SerialName("path_detail") val pathDetail: String?,
    @SerialName("skip_reason") val skipReason: String?,
    @SerialName("error_detail") val errorDetail: String?,
    val exit: Int?,
    val flags: Flags,
    @SerialName("rf_start") val rfStart: RfSnapshot?,
    @SerialName("rf_end") val rfEnd: RfSnapshot?,
    @SerialName("gps_start") val gpsStart: GpsSnapshot?,
    val path: TestPath?,
) : Record

@Serializable
@SerialName("radio")
data class Radio(
    override val v: Int = 1,
    override val dev: String,
    @SerialName("run_id") override val runId: String,
    override val seq: Long,
    override val ts: String,
    @SerialName("mono_ms") override val monoMs: Long,
    @SerialName("boot_id") override val bootId: String,
    val rat: String?,
    @SerialName("data_state") val dataState: String?,
    val plmn: String?,
    val pci: Int?,
    val nci: String?,
    val nrarfcn: Int?,
    val band: Int?,
    @SerialName("ss_rsrp") val ssRsrp: Double?,
    @SerialName("ss_rsrq") val ssRsrq: Double?,
    @SerialName("ss_sinr") val ssSinr: Double?,
    @SerialName("age_ms") val ageMs: Long?,
) : Record

@Serializable
@SerialName("gps")
data class Gps(
    override val v: Int = 1,
    override val dev: String,
    @SerialName("run_id") override val runId: String,
    override val seq: Long,
    override val ts: String,
    @SerialName("mono_ms") override val monoMs: Long,
    @SerialName("boot_id") override val bootId: String,
    val lat: Double?,
    val lon: Double?,
    @SerialName("acc_m") val accM: Double?,
    @SerialName("alt_m") val altM: Double?,
    @SerialName("spd_mps") val spdMps: Double?,
    @SerialName("brg_deg") val brgDeg: Double?,
    val provider: String?,
    @SerialName("age_ms") val ageMs: Long?,
    @SerialName("gps_time_offset_ms") val gpsTimeOffsetMs: Long?,
    /** Added within v1 (optional): satellites used in the fix and visible. */
    @SerialName("sats_used") val satsUsed: Int? = null,
    @SerialName("sats_visible") val satsVisible: Int? = null,
) : Record

@Serializable
@SerialName("event")
data class Event(
    override val v: Int = 1,
    override val dev: String,
    @SerialName("run_id") override val runId: String,
    override val seq: Long,
    override val ts: String,
    @SerialName("mono_ms") override val monoMs: Long,
    @SerialName("boot_id") override val bootId: String,
    val kind: EventKind,
    val detail: JsonObject?,
) : Record

@Serializable
enum class EventKind {
    @SerialName("cell_lost") CELL_LOST,
    @SerialName("cell_found") CELL_FOUND,
    @SerialName("cell_change") CELL_CHANGE,
    @SerialName("rat_change") RAT_CHANGE,
    @SerialName("ip_change") IP_CHANGE,
    @SerialName("wifi_on") WIFI_ON,
    @SerialName("gps_lost") GPS_LOST,
    @SerialName("gps_found") GPS_FOUND,
    @SerialName("thermal") THERMAL,
    @SerialName("storage_low") STORAGE_LOW,
    @SerialName("clock_jump") CLOCK_JUMP,
    @SerialName("iperf_exec_error") IPERF_EXEC_ERROR,
}

@Serializable
@SerialName("run_stop")
data class RunStop(
    override val v: Int = 1,
    override val dev: String,
    @SerialName("run_id") override val runId: String,
    override val seq: Long,
    override val ts: String,
    @SerialName("mono_ms") override val monoMs: Long,
    @SerialName("boot_id") override val bootId: String,
    val reason: String,
    @SerialName("final_seq") val finalSeq: Long,
    val counts: Map<String, Int>,
) : Record

@Serializable
@SerialName("run_resume")
data class RunResume(
    override val v: Int = 1,
    override val dev: String,
    @SerialName("run_id") override val runId: String,
    override val seq: Long,
    override val ts: String,
    @SerialName("mono_ms") override val monoMs: Long,
    @SerialName("boot_id") override val bootId: String,
    @SerialName("prev_boot_id") val prevBootId: String?,
    @SerialName("last_seq_before") val lastSeqBefore: Long,
    val reason: String,
) : Record
