package pt.ulr.probe.platform

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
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

    private val listener = LocationListener { loc ->
        last = loc
        offsetMs = loc.time - System.currentTimeMillis()
    }

    fun start() {
        lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1_000L, 0f, listener, Looper.getMainLooper())
    }

    fun stop() = runCatching { lm.removeUpdates(listener) }

    override fun latest(): GpsFix? {
        val l = last ?: return null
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
        )
    }
}
