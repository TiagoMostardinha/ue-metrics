package pt.ulr.probe.core.outcome

import pt.ulr.probe.core.iperf.IperfRun
import pt.ulr.probe.core.iperf.TestSummary
import pt.ulr.probe.core.path.NetworkPolicy
import pt.ulr.probe.core.schema.Outcome

/** Service state as reported by the phone. UNKNOWN (no reading) never counts as "no service". */
enum class Service { IN_SERVICE, OUT_OF_SERVICE, EMERGENCY_ONLY, UNKNOWN }

/** Radio and path state captured just before or just after a test. `null` fields are unknown. */
data class RadioCheck(
    val service: Service,
    val rat: String?,
    val plmn: String?,
    val cellIp: String?,
    val wifiDefault: Boolean?,
) {
    val isNr: Boolean? get() = rat?.startsWith("NR")
    val positivelyNoService: Boolean
        get() = service == Service.OUT_OF_SERVICE || service == Service.EMERGENCY_ONLY
}

/** How the iperf3 process ended. */
data class ExecInfo(
    /** The binary could not be started at all. */
    val execError: String? = null,
    /** Killed by the watchdog, or no interval arrived for too long. */
    val timedOut: Boolean = false,
    val exitCode: Int? = null,
)

data class Decision(
    val outcome: Outcome,
    val detail: String? = null,
    val pathDetail: String? = null,
    val skipReason: String? = null,
    val errorDetail: String? = null,
)

/**
 * Assigns exactly one [Outcome] to a test slot.
 *
 * [beforeTest] decides slots that must not run iperf3 at all; [afterTest] decides the rest.
 * A missing radio reading is never treated as "no service".
 */
object OutcomeMapper {
    /** Mobile bytes must cover at least this share of iperf3's bytes, or traffic left the 5G path. */
    const val MIN_MOBILE_SHARE = 0.8
    private const val MAX_ERROR_DETAIL = 512

    fun beforeTest(skipReason: String?, pre: RadioCheck, policy: NetworkPolicy): Decision? {
        if (skipReason != null) return Decision(Outcome.SKIPPED, skipReason = skipReason)
        pathProblem(pre, policy)?.let { return Decision(Outcome.PATH_WRONG, pathDetail = it) }
        if (pre.positivelyNoService) {
            return Decision(Outcome.COV_NO_SERVICE, detail = "service=${pre.service}")
        }
        if (pre.cellIp == null && pre.service == Service.IN_SERVICE) {
            return Decision(Outcome.COV_NO_SERVICE, detail = "no_cell_ip")
        }
        return null
    }

    fun afterTest(
        pre: RadioCheck,
        post: RadioCheck,
        policy: NetworkPolicy,
        exec: ExecInfo,
        run: IperfRun,
        summary: TestSummary,
        targetIntervals: Int,
        mobileBytesDelta: Long?,
    ): Decision {
        exec.execError?.let {
            return Decision(Outcome.TEST_ERROR, detail = "exec", errorDetail = it.take(MAX_ERROR_DETAIL))
        }

        val moved = summary.bytes ?: 0L
        val bytesProblem = if (moved > 0 && mobileBytesDelta != null && mobileBytesDelta < moved * MIN_MOBILE_SHARE) {
            "mobile_bytes=$mobileBytesDelta<${MIN_MOBILE_SHARE}x$moved"
        } else null
        val ipProblem = if (moved > 0 && pre.cellIp != null && post.cellIp != null && post.cellIp != pre.cellIp) {
            "cell_ip ${pre.cellIp}->${post.cellIp}"
        } else null
        val postPath = pathProblem(post, policy)?.takeIf { moved > 0 }
        (bytesProblem ?: ipProblem ?: postPath)?.let { return Decision(Outcome.PATH_WRONG, pathDetail = it) }

        val lost = lostCoverage(pre, post, policy)
        val complete = run.ended && run.error == null && summary.nIv >= targetIntervals && (summary.stallS ?: 0.0) == 0.0
        if (complete) return Decision(Outcome.OK)

        val gotData = moved > 0
        if (gotData) {
            return if (lost != null) Decision(Outcome.COV_DROP, detail = "partial;$lost")
            else Decision(Outcome.OK_PARTIAL, detail = partialDetail(run, summary, targetIntervals))
        }

        if (lost != null) return Decision(Outcome.COV_DROP, detail = lost)

        val err = run.error
        if (err != null) {
            val e = err.lowercase()
            val errorDetail = err.take(MAX_ERROR_DETAIL)
            return when {
                "busy" in e -> Decision(Outcome.SRV_FAULT, detail = "busy", errorDetail = errorDetail)
                "refused" in e -> Decision(Outcome.SRV_FAULT, detail = "refused", errorDetail = errorDetail)
                !run.started && ("timed out" in e || "unreachable" in e || "no route" in e) ->
                    Decision(Outcome.NET_NO_DATA, detail = "connect", errorDetail = errorDetail)
                "timed out" in e || "timeout" in e ->
                    Decision(Outcome.TEST_TIMEOUT, detail = "iperf_timeout", errorDetail = errorDetail)
                else -> Decision(Outcome.TEST_ERROR, detail = "iperf_error", errorDetail = errorDetail)
            }
        }
        if (exec.timedOut) return Decision(Outcome.TEST_TIMEOUT, detail = "watchdog")
        return Decision(
            Outcome.TEST_ERROR,
            detail = "no_data",
            errorDetail = "exit=${exec.exitCode} ended=${run.ended} malformed=${run.malformedLines}",
        )
    }

    private fun pathProblem(c: RadioCheck, policy: NetworkPolicy): String? = when {
        c.wifiDefault == true -> "wifi_default"
        policy.requireNr && c.isNr == false -> "rat=${c.rat}"
        policy.expectedPlmn != null && c.plmn != null && c.plmn != policy.expectedPlmn -> "plmn=${c.plmn}"
        else -> null
    }

    /** Why coverage was lost between [pre] and [post], or null if it wasn't (or isn't known). */
    private fun lostCoverage(pre: RadioCheck, post: RadioCheck, policy: NetworkPolicy): String? = when {
        post.positivelyNoService -> "post_service=${post.service}"
        policy.requireNr && pre.isNr == true && post.isNr == false -> "post_rat=${post.rat}"
        policy.expectedPlmn != null && pre.plmn == policy.expectedPlmn && post.plmn != null && post.plmn != policy.expectedPlmn ->
            "post_plmn=${post.plmn}"
        pre.cellIp != null && post.cellIp == null && post.service != Service.UNKNOWN -> "post_no_cell_ip"
        else -> null
    }

    private fun partialDetail(run: IperfRun, s: TestSummary, target: Int): String =
        "n_iv=${s.nIv}/$target stall_s=${s.stallS} ended=${run.ended}" + (run.error?.let { " error" } ?: "")
}
