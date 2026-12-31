package app.rommsync.work

import android.app.AlarmManager
import android.app.PendingIntent
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.FileObserver
import android.os.PowerManager
import android.os.SystemClock
import android.system.Os
import android.util.Log
import androidx.core.content.ContextCompat
import app.rommsync.data.App
import app.rommsync.data.AppEvent
import app.rommsync.data.Library
import app.rommsync.data.OpenPlay
import app.rommsync.data.PlayTracker
import app.rommsync.data.screenshotsOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Notes which of RomM's games is played here and for how long, and the screenshots taken meanwhile, and brings both to
 * RomM. [PlayTracker] tells it from the ROMs opened and the app in front; this has Android say so. While the screen is
 * off nothing happens but one last look, and another once a game slept in counts as over. [WorkService] keeps the app running for it.
 */
object PlayWatcher {
    private const val TAG = "RommSyncPlay"
    private const val LOOK_MS = 15_000L
    private const val NOTED_MS = 2_000L
    /** How far back the app now in front may have come there. */
    private const val BEFORE_MS = 6 * 3600_000L
    /** How often what RomM couldn't be given is tried again. What's new is brought at once. */
    private const val SEND_MS = 10 * 60_000L
    /** For how long at most the device is kept from sleeping, to look and to bring RomM what's new. */
    private const val AWAKE_MS = 60_000L
    private const val OVER = "app.rommsync.PLAY_OVER"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sending = AtomicBoolean()

    /** The game that's in front, or was as the display went off, as of the last look; null if that isn't known, or not looked at. */
    @Volatile var running: Int? = null
        private set(v) { val was = field; field = v; if (was != null && was != v) SaveWatcher.gameLeft() }

    fun follow(context: Context, tracking: StateFlow<Boolean>) {
        scope.launch { tracking.collectLatest { if (it) keepUp({ Log.w(TAG, "Stopped watching what's played", it) }) { watch(context) } } }
    }

    private suspend fun watch(context: Context) = coroutineScope {
        val power = context.getSystemService(PowerManager::class.java)
        val usage = context.getSystemService(UsageStatsManager::class.java)
        val log = App.plays
        val wakes = Channel<Unit>(Channel.CONFLATED)
        // Which apps are games isn't known yet when Android started the app by itself.
        if (App.apps.value == null) App.refreshApps()
        val before = log.now().open
        val tracker = PlayTracker(App::runsRoms, App::gameThatIs, before, log.now().resting)
        val alarms = context.getSystemService(AlarmManager::class.java)
        val over = PendingIntent.getBroadcast(context, 0, Intent(OVER).setPackage(context.packageName), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val awake = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "rommsync:play").apply { setReferenceCounted(false) }
        val screen = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                if (i.action == Intent.ACTION_SCREEN_ON) tracker.woke(System.currentTimeMillis()) else awake.acquire(AWAKE_MS)
                wakes.trySend(Unit)
            }
        }
        val files = Files(tracker)
        val started = System.currentTimeMillis()
        // Android goes on noting which app is in front, so a game going on as the app was closed is followed from its start.
        var from = before?.start ?: started
        val tried = AtomicLong()
        // A play has ended, or a screenshot was taken, since RomM was last tried.
        var due = false
        // At once as games come and go, or one started right after would be missed. RomM is in reach then, too.
        val following = launch { App.library.collect { files.follow(it); if (it.games.isNotEmpty()) { tried.set(0); wakes.trySend(Unit) } } }
        var told = false
        try {
            ContextCompat.registerReceiver(context, screen, IntentFilter().apply { addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_SCREEN_OFF); addAction(OVER) }, ContextCompat.RECEIVER_NOT_EXPORTED)
            told = true
            tracker.begin(events(usage, from - BEFORE_MS, from), from)
            while (true) {
                try {
                    files.follow(App.library.value)
                    // Android takes a moment to note what an app did: asked for too soon, it would be missed.
                    val now = maxOf(from, System.currentTimeMillis() - NOTED_MS)
                    val was = tracker.current to tracker.resting
                    val done = tracker.update(events(usage, from, now), now)
                    from = now
                    val open = tracker.current
                    running = tracker.running
                    // Before the play is noted as over: were the app closed in between, they'd be looked for no more.
                    if (App.settings.sendShots.value) {
                        val at = System.currentTimeMillis()
                        fun note(p: OpenPlay, over: Boolean) { if (log.addShots(p.romId, screenshotsOf(p, over, shotFolders(), at))) due = true }
                        tracker.ended.forEach { note(it, over = true) }
                        open?.let { note(it, over = false) }
                    }
                    if (done.isNotEmpty() || open to tracker.resting != was) log.add(done, open, tracker.resting)
                    if (done.isNotEmpty()) due = true
                    if (log.now().waiting(App.settings.sendShots.value) > 0 && (due || now - tried.get() > SEND_MS) && send { wakes.trySend(Unit) }) { tried.set(now); due = false }
                } catch (e: CancellationException) { throw e } catch (e: Exception) {
                    currentCoroutineContext().ensureActive()
                    Log.w(TAG, "Couldn't look at what's played: ${e.message}")
                }
                // Off, a last look follows once Android has noted it, and then none until it's on.
                if (power.isInteractive) withTimeoutOrNull(LOOK_MS) { wakes.receive() } else {
                    // Asleep in a game, it's over after a while: told then, and not only once the device wakes.
                    tracker.current?.let { p ->
                        val left = p.last + PlayTracker.GAP_MS + 2 * NOTED_MS - System.currentTimeMillis()
                        alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + left.coerceIn(10_000L, PlayTracker.GAP_MS + 10_000L), over)
                    }
                    // What's being sent wakes this again when it's done.
                    if (!sending.get()) awake.release()
                    wakes.receive()
                    if (!power.isInteractive) awake.acquire(AWAKE_MS)
                }
                if (!power.isInteractive) delay(NOTED_MS + 1_000)
            }
        } finally {
            running = null
            alarms.cancel(over)
            awake.release()
            following.cancel()
            files.stop()
            if (told) context.unregisterReceiver(screen)
            log.add(tracker.stop(), null)
            // Nothing looks after what waits from here on.
            if (log.now().waiting(App.settings.sendShots.value) > 0) send {}
        }
    }

    /** Brings RomM what waits, if it can be reached, and calls [then]. False if it's still being brought something. */
    private fun send(then: () -> Unit): Boolean {
        if (!sending.compareAndSet(false, true)) return false
        val gen = App.remote.generationNow()
        // By itself: it can take long, and what's played goes on.
        scope.launch {
            try {
                if (App.inReach()) App.plays.send(App.remote.client(gen), App.settings.rommDeviceId, App.settings.sendShots.value)
            } catch (e: Exception) { Log.w(TAG, "RomM didn't take what was played: ${e.message}") } finally { sending.set(false); then() }
        }
        return true
    }

    private fun events(usage: UsageStatsManager, from: Long, to: Long): List<AppEvent> = buildList {
        val all = usage.queryEvents(from, to) ?: return@buildList
        val e = UsageEvents.Event()
        while (all.getNextEvent(e)) when (e.eventType) {
            UsageEvents.Event.ACTIVITY_RESUMED -> add(AppEvent(e.timeStamp, e.packageName, e.className, front = true))
            UsageEvents.Event.ACTIVITY_PAUSED, UsageEvents.Event.ACTIVITY_STOPPED -> add(AppEvent(e.timeStamp, e.packageName, e.className))
            UsageEvents.Event.SCREEN_NON_INTERACTIVE, UsageEvents.Event.DEVICE_SHUTDOWN -> add(AppEvent(e.timeStamp, null))
        }
    }

    /** Where Android saves screenshots. */
    private fun shotFolders(): List<File> = App.settings.volumes().flatMap { v -> listOf("Pictures/Screenshots", "DCIM/Screenshots").map { File(v, it) } }

    /** Has Android tell of the ROMs opened and closed, for [tracker]. */
    private class Files(private val tracker: PlayTracker) {
        private var library: Library? = null
        /** The recomps of the games, as of the comparison at [recompsAt]. Looking for them reads the platforms' folders. */
        private var recomps = emptyMap<Int, List<String>>()
        private var recompsAt: Long? = null
        private val observers = HashMap<String, FileObserver>()
        /** The folders to watch, also those that aren't there now, as on a card not mounted yet. */
        private var wanted = emptySet<String>()
        /** Which game a file is, and which one everything in a folder is of. */
        @Volatile private var byFile = emptyMap<String, Int>()
        @Volatile private var byFolder = emptyMap<String, Int>()
        /** Files this app itself has open. */
        private val own = HashSet<String>()
        private var stopped = false

        @Synchronized fun follow(now: Library) {
            if (stopped) return
            if (now === library) return observe()
            library = now
            val all = now.games
            // Not compared yet since the app was started: they're where they were.
            if (all.isEmpty()) return App.plays.places.let { watch(it.files, it.folders) }
            if (recompsAt != now.at) { recomps = App.extras.recompsOf(all); recompsAt = now.at }
            val files = HashMap<String, Int>()
            val folders = HashMap<String, Int>()
            for (g in all) {
                val id = g.romId ?: continue
                for (path in listOfNotNull(g.path, g.recomp) + g.loose + recomps[id].orEmpty()) {
                    val f = File(path)
                    if (!f.isDirectory) files[path] = id
                    else f.walkTopDown().maxDepth(DEPTH).filter { it.isDirectory }.take(PER_GAME).forEach { folders[it.path] = id }
                }
            }
            App.plays.setPlaces(files, folders, all.mapNotNull { g -> g.installed?.let { i -> g.romId?.let { i.pkg to it } } }.toMap())
            watch(files, folders)
        }

        /** A folder that's gone has nothing to tell any more; one made anew in its place is looked for next time. */
        @Synchronized private fun lost(dir: String) { observers.remove(dir)?.stopWatching(); library = null; recompsAt = null }

        /** Whether it's this app that opened or closed [path], to compare or upload it. */
        private fun byItself(path: String, opened: Boolean): Boolean {
            if (!opened) return own.remove(path)
            return (App.jobs.active() && isOwn(path)).also { if (it) own += path }
        }

        private fun watch(files: Map<String, Int>, folders: Map<String, Int>) {
            byFile = files
            byFolder = folders
            wanted = (files.keys.mapNotNull { File(it).parent } + folders.keys).toSet().take(MOST).toSet()
            (observers.keys - wanted).forEach { observers.remove(it)?.stopWatching() }
            observe()
        }

        private fun observe() {
            // Android says nothing of a folder that isn't there, not even once it is.
            (wanted - observers.keys).filter { File(it).isDirectory }.forEach { dir ->
                observers[dir] = object : FileObserver(File(dir), OPEN or CLOSE_NOWRITE or CLOSE_WRITE or DELETE_SELF or MOVE_SELF) {
                    override fun onEvent(event: Int, name: String?) {
                        if (event and (DELETE_SELF or MOVE_SELF) != 0) return lost(dir)
                        // Listing a folder opens it as well.
                        if (name == null || event and IS_FOLDER != 0) return
                        val id = byFolder[dir] ?: byFile["$dir/$name"] ?: return
                        val opened = event and OPEN != 0
                        if (byItself("$dir/$name", opened)) return
                        if (opened) tracker.opened(id, System.currentTimeMillis(), "$dir/$name") else tracker.closed(id, "$dir/$name")
                    }
                }.also { it.startWatching() }
            }
        }

        private fun isOwn(path: String) = File("/proc/self/fd").list().orEmpty().any { runCatching { Os.readlink("/proc/self/fd/$it") }.getOrNull() == path }

        @Synchronized fun stop() { stopped = true; observers.values.forEach { it.stopWatching() }; observers.clear() }
    }

    /** How deep into a game that's a folder is looked, and how many folders are followed of one and in all: Android has only so many to give. */
    private const val DEPTH = 5
    private const val PER_GAME = 40
    private const val MOST = 4_000
    /** Linux's IN_ISDIR. */
    private const val IS_FOLDER = 0x40000000
}
