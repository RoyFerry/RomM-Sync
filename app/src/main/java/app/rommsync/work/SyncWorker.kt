package app.rommsync.work

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.rommsync.data.App
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.TimeUnit

/**
 * Syncs saves and save states with RomM as often as the user set, while there's a network and the battery
 * isn't low, once a sync has been run by hand. The syncs are Jobs; this waits for them so Android
 * keeps the app running.
 */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        // It asks RomM first, and waits for that.
        val ids = withContext(Dispatchers.IO) { runCatching { if (App.awaitSignIn()) App.autoSync() else emptyList() }.getOrDefault(emptyList()) }
        // A sync takes seconds to minutes. Android stops this after ten: the sync itself may still go on.
        withTimeoutOrNull(9 * 60_000L) { App.jobs.list.first { l -> l.none { it.id in ids && it.state in setOf("waiting", "running") } } }
        return Result.success()
    }

    companion object {
        private const val NAME = "save-sync"

        /** Keeps the schedule as it's set in the app. */
        fun follow(context: Context) {
            CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
                var first = true
                combine(App.settings.syncAuto, App.settings.syncEvery) { auto, every -> if (auto) every else 0 }.distinctUntilChanged().collect { minutes ->
                    // The one there goes on as it was when the app starts: only a change moves it.
                    schedule(context, minutes, if (first) ExistingPeriodicWorkPolicy.KEEP else ExistingPeriodicWorkPolicy.UPDATE)
                    first = false
                }
            }
        }

        private fun schedule(context: Context, minutes: Int, existing: ExistingPeriodicWorkPolicy) {
            if (minutes <= 0) { runCatching { WorkManager.getInstance(context).cancelUniqueWork(NAME) }; return }
            // Android runs none more often than every 15 minutes.
            val request = PeriodicWorkRequestBuilder<SyncWorker>(minutes.toLong(), TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).setRequiresBatteryNotLow(true).build())
                .build()
            runCatching { WorkManager.getInstance(context).enqueueUniquePeriodicWork(NAME, existing, request) }
        }
    }
}
