package pt.ulr.probe.platform

import android.annotation.SuppressLint
import android.content.Context
import android.os.SystemClock
import android.telephony.CellIdentityNr
import android.telephony.CellInfo
import android.telephony.CellInfoLte
import android.telephony.CellInfoNr
import android.telephony.CellSignalStrengthNr
import android.telephony.ServiceState
import android.telephony.SignalStrength
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import kotlinx.coroutines.suspendCancellableCoroutine
import pt.ulr.probe.core.outcome.RadioCheck
import pt.ulr.probe.core.outcome.Service
import pt.ulr.probe.core.radio.RadioRanges
import pt.ulr.probe.core.radio.inRangeOrNull
import pt.ulr.probe.core.radio.nciOrNull
import pt.ulr.probe.core.radio.plmnOf
import pt.ulr.probe.core.run.RadioFields
import pt.ulr.probe.core.run.RadioReading
import pt.ulr.probe.core.run.RadioSource
import pt.ulr.probe.core.schema.RfSnapshot
import java.util.concurrent.Executors
import kotlin.coroutines.resume

/**
 * NR radio readings from TelephonyManager.
 *
 * Signal strength and service state arrive through a TelephonyCallback on a dedicated thread;
 * each [read] also asks for a fresh CellInfo (PCI, NCI, ARFCN, band). Every value carries its
 * age, because Android may serve cached values, especially with the screen off.
 * Requires READ_PHONE_STATE and ACCESS_FINE_LOCATION.
 */
@SuppressLint("MissingPermission") // permissions are requested by the UI before a run starts
class AndroidRadioSource(context: Context, private val path: CellularPath) : RadioSource {
    private val tm = context.getSystemService(TelephonyManager::class.java)
    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "radio").apply { isDaemon = true } }

    @Volatile private var signal: SignalStrength? = null
    @Volatile private var signalAtMs: Long = 0
    @Volatile private var service: ServiceState? = null

    private val callback = object : TelephonyCallback(),
        TelephonyCallback.SignalStrengthsListener,
        TelephonyCallback.ServiceStateListener {
        override fun onSignalStrengthsChanged(s: SignalStrength) {
            signal = s
            signalAtMs = SystemClock.elapsedRealtime()
        }

        override fun onServiceStateChanged(s: ServiceState) {
            service = s
        }
    }

    fun start() = tm.registerTelephonyCallback(executor, callback)

    /** Network operator name shown by the phone (e.g. the private network or the SIM's carrier). */
    fun operatorName(): String? = runCatching { tm.networkOperatorName }.getOrNull()?.takeIf { it.isNotBlank() }

    fun stop() = runCatching { tm.unregisterTelephonyCallback(callback) }

    override suspend fun read(): RadioReading {
        val cells = freshCellInfo()
        val now = SystemClock.elapsedRealtime()
        val nrCell = cells?.filterIsInstance<CellInfoNr>()?.firstOrNull { it.isRegistered }
        val lteCell = cells?.filterIsInstance<CellInfoLte>()?.firstOrNull { it.isRegistered }
        val id = nrCell?.cellIdentity as? CellIdentityNr

        // Prefer the signal callback (updates more often); fall back to the registered NR cell.
        val sigNr = signal?.getCellSignalStrengths(CellSignalStrengthNr::class.java)?.firstOrNull()
        val nrSig = sigNr ?: nrCell?.cellSignalStrength as? CellSignalStrengthNr
        val sigAge = when {
            sigNr != null -> now - signalAtMs
            nrCell != null -> now - nrCell.timestampMillis
            else -> null
        }

        // dataNetworkType is UNKNOWN while no data session is active; a registered NR cell still means NR.
        val rat = ratName(tm.dataNetworkType) ?: when {
            nrCell != null -> "NR_SA"
            lteCell != null -> "LTE"
            else -> null
        }
        val svc = when (service?.state) {
            ServiceState.STATE_IN_SERVICE -> Service.IN_SERVICE
            ServiceState.STATE_OUT_OF_SERVICE, ServiceState.STATE_POWER_OFF -> Service.OUT_OF_SERVICE
            ServiceState.STATE_EMERGENCY_ONLY -> Service.EMERGENCY_ONLY
            else -> Service.UNKNOWN
        }
        val plmn = plmnOf(id?.mccString, id?.mncString)
            ?: lteCell?.cellIdentity?.let { plmnOf(it.mccString, it.mncString) }
            ?: service?.operatorNumeric?.takeIf { it.isNotBlank() }

        val pci = id?.pci?.inRangeOrNull(RadioRanges.PCI)
        val rsrp = nrSig?.ssRsrp?.inRangeOrNull(RadioRanges.SS_RSRP)?.toDouble()
        val sinr = nrSig?.ssSinr?.inRangeOrNull(RadioRanges.SS_SINR)?.toDouble()
        val fields = RadioFields(
            rat = rat,
            dataState = dataStateName(tm.dataState),
            plmn = plmn,
            pci = pci,
            nci = id?.nci?.nciOrNull(),
            nrarfcn = id?.nrarfcn?.inRangeOrNull(RadioRanges.NRARFCN),
            band = id?.bands?.firstOrNull()?.inRangeOrNull(RadioRanges.BAND),
            ssRsrp = rsrp,
            ssRsrq = nrSig?.ssRsrq?.inRangeOrNull(RadioRanges.SS_RSRQ)?.toDouble(),
            ssSinr = sinr,
            ageMs = sigAge,
        )
        return RadioReading(
            check = RadioCheck(svc, rat, plmn, path.cellIp, path.wifiIsDefault()),
            rf = RfSnapshot(pci, rsrp, sinr, sigAge),
            fields = fields,
        )
    }

    /** Asks the modem for current cell info; falls back to the cached list if that fails. */
    private suspend fun freshCellInfo(): List<CellInfo>? = try {
        suspendCancellableCoroutine { cont ->
            tm.requestCellInfoUpdate(executor, object : TelephonyManager.CellInfoCallback() {
                override fun onCellInfo(cellInfo: MutableList<CellInfo>) {
                    if (cont.isActive) cont.resume(cellInfo)
                }

                override fun onError(errorCode: Int, detail: Throwable?) {
                    if (cont.isActive) cont.resume(runCatching { tm.allCellInfo }.getOrNull())
                }
            })
        }
    } catch (e: SecurityException) {
        null
    }

    private fun ratName(type: Int): String? = when (type) {
        TelephonyManager.NETWORK_TYPE_NR -> "NR_SA"
        TelephonyManager.NETWORK_TYPE_LTE -> "LTE"
        TelephonyManager.NETWORK_TYPE_UNKNOWN -> null
        else -> "OTHER_$type"
    }

    private fun dataStateName(state: Int): String = when (state) {
        TelephonyManager.DATA_CONNECTED -> "CONNECTED"
        TelephonyManager.DATA_CONNECTING -> "CONNECTING"
        TelephonyManager.DATA_DISCONNECTED -> "DISCONNECTED"
        TelephonyManager.DATA_SUSPENDED -> "SUSPENDED"
        TelephonyManager.DATA_DISCONNECTING -> "DISCONNECTING"
        else -> "UNKNOWN"
    }
}
