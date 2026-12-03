package pt.ulr.probe.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import pt.ulr.probe.MainActivity
import pt.ulr.probe.core.run.RunState
import pt.ulr.probe.graph

/**
 * Keeps a run alive with the screen off: a `location`-type foreground service (not `dataSync`,
 * which Android 15 caps at 6 h a day) plus a partial wakelock while a run is active.
 *
 * Runs are only started and stopped from the UI. If Android kills and restarts the process
 * mid-run (START_STICKY), the interrupted run is resumed with a `run_resume` record.
 */
class ProbeService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null
    private var watcher: Job? = null

    private class PendingStart(val label: String?)

    @Volatile private var pendingStart: PendingStart? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIFICATION_ID, notification("Measuring"), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        val g = graph
        g.acquireSensors("service")
        acquireWakeLock()
        when (intent?.action) {
            ACTION_START -> {
                val label = intent.getStringExtra(EXTRA_LABEL)
                // If the previous run is still finishing its last test, start this one once it is idle.
                if (!g.controller.start(g.settings.load(), label)) pendingStart = PendingStart(label)
            }
            ACTION_STOP -> g.controller.stop()
            null -> g.controller.resumeInterrupted() // restarted by the system after a kill
        }
        if (watcher == null) {
            watcher = g.scope.launch {
                g.controller.live.collectLatest { s ->
                    val next = pendingStart
                    when {
                        s.state != RunState.IDLE -> updateNotification(s.runId, s.lastSeq, s.alert)
                        next != null -> {
                            pendingStart = null
                            g.controller.start(g.settings.load(), next.label)
                        }
                        else -> stopSelfCleanly()
                    }
                }
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        watcher?.cancel()
        watcher = null
        releaseWakeLock()
        graph.releaseSensors("service")
        super.onDestroy()
    }

    private fun stopSelfCleanly() {
        releaseWakeLock()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ulr:run")
            .apply {
                setReferenceCounted(false)
                acquire(WAKELOCK_LIMIT_MS) // safety net; released as soon as the run ends
            }
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    private fun updateNotification(runId: String?, seq: Long, alert: String?) {
        val text = alert ?: "Run ${runId ?: "…"} · $seq records"
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(text))
    }

    private fun notification(text: String): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Measurement run", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("ulr")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(open)
            .build()
    }

    companion object {
        private const val CHANNEL = "run"
        private const val NOTIFICATION_ID = 1
        private const val WAKELOCK_LIMIT_MS = 10L * 60 * 60 * 1000
        const val ACTION_START = "pt.ulr.probe.START"
        const val ACTION_STOP = "pt.ulr.probe.STOP"
        const val EXTRA_LABEL = "label"

        fun start(context: Context, label: String?) = context.startForegroundService(
            Intent(context, ProbeService::class.java).setAction(ACTION_START).putExtra(EXTRA_LABEL, label))

        fun stop(context: Context) = context.startService(
            Intent(context, ProbeService::class.java).setAction(ACTION_STOP))
    }
}
