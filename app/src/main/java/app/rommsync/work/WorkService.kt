package app.rommsync.work

import app.rommsync.data.App
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.delay
import kotlinx.coroutines.cancel
import kotlinx.coroutines.Job
import app.rommsync.ui.active
import app.rommsync.ui.AppJobs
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
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.rommsync.MainActivity
import app.rommsync.jobs.Jobs
import app.rommsync.ui.activityTitle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Keeps the app alive, with a partial wake lock and a Wi-Fi lock, while Jobs are running, so a
 * download, upload or sync finishes with the screen off or the app in the background. Started and stopped by
 * [follow] as Jobs come and go. While saves are watched, or what's played, it stays between Jobs too, without the locks:
 * Android would soon stop the app otherwise.
 */
class WorkService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null
    /** Pulls and pushes to a Remote Library need the network with the screen off too. */
    private var wifiLock: android.net.wifi.WifiManager.WifiLock? = null
    @Volatile private var lastStartId = 0
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var holding: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Transfers and syncing", NotificationManager.IMPORTANCE_LOW))
        // Always go foreground first: Android kills an app whose service was started this way
        // and doesn't, even if the work it was for is already over.
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(now), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } catch (e: IllegalStateException) {
            // Started again by Android itself, which may then not allow this. Coming into view starts it anew.
            Log.w(TAG, "Couldn't keep the app awake: ${e.message}")
            stopSelf()
            return START_NOT_STICKY
        }
        lastStartId = startId
        if (now == null) {
            // With its start id: a start sent meanwhile (a new Job) keeps the service running.
            stopSelf(startId)
            return START_NOT_STICKY
        }
        instance = this
        hold(now?.idle == false)
        // Should Android stop the app for memory, it starts it again to go on watching. Also when that's
        // off now: it may come on while this runs. With nothing to do then, it stops itself above.
        return START_STICKY
    }

    /** Keeps the device and its Wi-Fi awake, or with [on] false lets them sleep. */
    private fun hold(on: Boolean) {
        if (!on) {
            holding?.cancel()
            holding = null
            wakeLock?.takeIf { it.isHeld }?.release()
            wifiLock?.takeIf { it.isHeld }?.release()
            return
        }
        val lock = wakeLock ?: getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "rommsync:work")
            .apply { setReferenceCounted(false) }.also { wakeLock = it }
        // Renewed for as long as there's work: one Job can be hundreds of games. It runs out by itself should this ever fail to let go.
        if (holding == null) holding = scope.launch { while (true) { lock.acquire(2 * HOLD_MS); delay(HOLD_MS) } }
        if (wifiLock?.isHeld != true) runCatching {
            val wifi = applicationContext.getSystemService(android.net.wifi.WifiManager::class.java)
            wifiLock = wifi.createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF, "rommsync:work").apply { setReferenceCounted(false); acquire() }
        }
    }

    private fun notification(work: Shown?): Notification {
        // As the launcher opens it, which brings back the app as it was left rather than a second one over it.
        val app = packageManager.getLaunchIntentForPackage(packageName) ?: Intent(this, MainActivity::class.java)
        val open = PendingIntent.getActivity(this, 0, app, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("RomM Sync")
            .setContentText(work?.title ?: "Working with RomM")
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .apply { work?.percent?.let { setProgress(100, it, false) } }
            .build()
    }

    override fun onDestroy() {
        scope.cancel()
        if (instance === this) instance = null
        wakeLock?.takeIf { it.isHeld }?.release()
        wifiLock?.takeIf { it.isHeld }?.release()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "RommSyncWork"
        private const val CHANNEL = "work"
        private const val NOTIFICATION_ID = 2
        /** The wake lock is renewed this often, and lasts twice as long. */
        private const val HOLD_MS = 30 * 60_000L

        /** What the notification says: the work going on, and how much of it is done if that's known. */
        private data class Shown(val title: String, val percent: Int?, val idle: Boolean = false)
        private fun idle(watching: Boolean, tracking: Boolean) = when {
            watching && tracking -> "Watching saves and play time"
            watching -> "Watching saves for changes"
            tracking -> "Tracking play time"
            else -> null
        }?.let { Shown(it, null, idle = true) }

        /** The work the service is wanted for; it stops itself once there's none. */
        @Volatile private var now: Shown? = null
        /** The service while it runs, and hasn't been told to stop. */
        @Volatile private var instance: WorkService? = null

        /** Runs the service whenever [jobs] has work waiting or running, and while [watching] saves or [tracking] what's played. */
        fun follow(context: Context, jobs: Jobs, watching: StateFlow<Boolean>, tracking: StateFlow<Boolean>) {
            // Set already when Android starts the service again by itself, which comes before the first of what's collected.
            now = idle(watching.value, tracking.value)
            CoroutineScope(SupervisorJob() + Dispatchers.Main).launch {
                /** The work Android wouldn't start it for: not asked again at each percent of it, only once the app is back in view. */
                var refused: String? = null
                // Clearing up after an earlier run is over in a moment, and needs no network.
                val working = jobs.list.map { l -> l.filter { it.active() && it.label != AppJobs.TIDY }.let { a -> a.firstOrNull { it.state == "running" } ?: a.firstOrNull() }?.let { Shown(activityTitle(it), if (it.total > 0) (it.done * 100 / it.total).toInt().coerceIn(0, 100) else null) } }
                // Coming into view is a new chance to start it.
                combine(working, watching, tracking, App.visible) { work, watch, track, visible -> (work ?: idle(watch, track)) to visible }
                    .distinctUntilChanged().conflate()
                    .collect { (work, _) ->
                        now = work
                        if (work == null) refused = null
                        val running = instance
                        when {
                            // Told directly: Android may not let an app in the background start it, not even again.
                            work != null && running != null -> {
                                running.getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, running.notification(work))
                                running.hold(!work.idle)
                                // Android drops notifications that change more often.
                                delay(500)
                            }
                            // Not allowed while the app is fully in the background on newer Android;
                            // Jobs then still run, just without this guarantee.
                            work != null -> if (refused != work.title || App.visible.value) runCatching { ContextCompat.startForegroundService(context, Intent(context, WorkService::class.java)) }
                                .onSuccess { refused = null }
                                .onFailure { refused = work.title; Log.w(TAG, "Couldn't keep the app awake for ${work.title}: ${it.message}") }
                            // Never stopService(): if it hasn't reached startForeground() yet, that
                            // crashes the app. It stops itself when it starts, or now if it's running.
                            running != null -> { instance = null; running.stopSelf(running.lastStartId) }
                        }
                    }
            }
        }
    }
}
