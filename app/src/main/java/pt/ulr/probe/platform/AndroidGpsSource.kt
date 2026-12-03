package pt.ulr.probe.platform

import android.annotation.SuppressLint
import android.content.Context
import android.location.GnssStatus
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import pt.ulr.probe.core.run.GpsFix
import pt.ulr.probe.core.run.GpsSource

/**
 * Continuous fixes from the GPS provider at 1 s (no Google Play services, so the app also
 * suits F-Droid). [latest] never blocks; it returns the last fix with its current age.
 */
@SuppressLint("MissingPermission") // ACCESS_FINE_LOCATION is requested by the UI before a run
class AndroidGpsSource(context: Context) : GpsSource {
    private val lm = context.getSystemService(LocationManager::class.java)

    @Volatile private var last: Location? = null
    /** GPS time minus phone wall-clock time when the last fix arrived. */
    @Volatile private var offsetMs: Long? = null

    @Volatile private var satsUsed: Int? = null
    @Volatile private var satsVisible: Int? = null

    private val gnss = object : GnssStatus.Callback() {
        override fun onSatelliteStatusChanged(status: GnssStatus) {
            satsVisible = status.satelliteCount
            satsUsed = (0 until status.satelliteCount).count { status.usedInFix(it) }
        }

        override fun onStopped() {
            satsUsed = null
            satsVisible = null
        }
    }

    private val listener = LocationListener { loc ->
        last = loc
        offsetMs = loc.time - System.currentTimeMillis()
    }

    fun start() {
        lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1_000L, 0f, listener, Looper.getMainLooper())
        lm.registerGnssStatusCallback(gnss, Handler(Looper.getMainLooper()))
    }

    fun stop() {
        runCatching { lm.removeUpdates(listener) }
        runCatching { lm.unregisterGnssStatusCallback(gnss) }
    }

    override fun latest(): GpsFix? {
        val l = last ?: return if (satsVisible != null) emptyFix() else null
        val ageMs = (SystemClock.elapsedRealtimeNanos() - l.elapsedRealtimeNanos) / 1_000_000
        return GpsFix(
            lat = l.latitude,
            lon = l.longitude,
            accM = if (l.hasAccuracy()) l.accuracy.toDouble() else null,
            altM = if (l.hasAltitude()) l.altitude else null,
            spdMps = if (l.hasSpeed()) l.speed.toDouble() else null,
            brgDeg = if (l.hasBearing()) l.bearing.toDouble() else null,
            provider = l.provider,
            ageMs = ageMs,
            gpsTimeOffsetMs = offsetMs,
            satsUsed = satsUsed,
            satsVisible = satsVisible,
        )
    }

    /** No fix yet, but satellites are already being tracked: show the counts. */
    private fun emptyFix() = GpsFix(null, null, null, null, null, null, "gps", null, null, satsUsed, satsVisible)
}
