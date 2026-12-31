package app.rommsync.work

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.os.FileObserver
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import app.rommsync.data.App
import app.rommsync.romm.RommJobs
import app.rommsync.romm.SaveWatch
import app.rommsync.romm.WatchedFiles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Syncs saves and save states as they change, here or on RomM: tells [SaveWatch] of the files, the
 * screen and the network. Nothing happens while the device sleeps; what changed on RomM meanwhile is
 * found as it wakes. [WorkService] keeps the app running for it.
 */
object SaveWatcher {
    private const val TAG = "RommSyncWatch"
    /** Long enough to sync what a game saved as the screen went off: [WorkService] takes over once that has begun. */
    private const val LEAVING_MS = 60_000L
    /** How long after the device starts a folder that's missing may be on an SD card that isn't mounted yet. */
    private const val MOUNTING_MS = 3 * 60_000L
    /** Asleep, waits longer than this let the device sleep. */
    private const val SLEEP_MS = 15_000L
    /** How long RomM is taken to be in reach, or not, once it was looked at. */
    private const val REACH_MS = 5_000L

    /** Has the one watching now ask RomM. */
    @Volatile private var leave: (() -> Unit)? = null

    /** A game was left: what RomM has newer for it isn't held back any more. */
    fun gameLeft() { leave?.invoke() }

    fun follow(context: Context, watching: StateFlow<Boolean>) {
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch { watching.collectLatest { if (it) keepUp({ Log.w(TAG, "Stopped watching saves", it) }) { watch(context) } } }
    }

    private suspend fun watch(context: Context) {
        val power = context.getSystemService(PowerManager::class.java)
        val network = context.getSystemService(ConnectivityManager::class.java)
        val awake = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "rommsync:watch").apply { setReferenceCounted(false) }
        val wakes = Channel<Unit>(Channel.CONFLATED)
        val moved = AtomicBoolean()
        val saves = watchOf(App.saves, RommJobs.SYNC_SAVES, ofStates = false)
        val states = watchOf(App.states, RommJobs.SYNC_STATES, ofStates = true)
        val both = listOf(saves, states)
        leave = { both.forEach { it.woke() }; wakes.trySend(Unit) }
        val screen = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                if (i.action == Intent.ACTION_SCREEN_ON) both.forEach { it.woke() } else awake.acquire(LEAVING_MS)
                wakes.trySend(Unit)
            }
        }
        val networks = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(n: Network) { moved.set(true); wakes.trySend(Unit) }
        }
        val folders = Folders {
            // Written as the screen went off, say.
            if (!power.isInteractive) awake.acquire(LEAVING_MS)
            wakes.trySend(Unit)
        }
        var told = false
        var following = false
        try {
            context.registerReceiver(screen, IntentFilter().apply { addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_SCREEN_OFF) })
            told = true
            following = runCatching { network.registerDefaultNetworkCallback(networks) }.isSuccess
            while (SystemClock.elapsedRealtime() < MOUNTING_MS && missing()) delay(10_000)
            while (true) {
                val wait = try {
                    val withStates = App.settings.stateSyncOn && App.states.everSynced
                    folders.look { App.saves.watchedFolders().associateWith { true }.let { s -> if (withStates) App.states.watchedFolders().associateWith { false } + s else s } }
                    if (moved.getAndSet(false)) {
                        reached = false to 0L
                        // Home or away may have changed with it.
                        App.resolveAddress()
                        both.forEach { it.networkChanged() }
                    }
                    val on = power.isInteractive
                    val first = saves.step(on)
                    // That may have taken longer than it's held for.
                    if (!on && awake.isHeld) awake.acquire(LEAVING_MS)
                    minOf(first, if (withStates) states.step(on) else SaveWatch.IDLE_MS)
                } catch (e: Exception) {
                    currentCoroutineContext().ensureActive()
                    Log.w(TAG, "Couldn't look for changed saves: ${e.message}")
                    SaveWatch.ASK_MS
                }
                if (!wakes.tryReceive().isSuccess) {
                    if (awake.isHeld && (power.isInteractive || wait > SLEEP_MS)) awake.release()
                    withTimeoutOrNull(wait) { wakes.receive() }
                }
                // A file being written tells of it many times over.
                delay(SaveWatch.SHORTEST_MS)
            }
        } finally {
            leave = null
            folders.stop()
            if (told) context.unregisterReceiver(screen)
            if (following) runCatching { network.unregisterNetworkCallback(networks) }
            if (awake.isHeld) awake.release()
        }
    }

    /** Whether RomM answered, and when: saves and states ask right after each other, and away from it each has to wait for no answer. */
    @Volatile private var reached = false to 0L
    private fun inReach(): Boolean {
        val (was, at) = reached
        if (at > 0 && SystemClock.elapsedRealtime() - at < REACH_MS) return was
        return App.inReach().also { reached = it to SystemClock.elapsedRealtime() }
    }

    private fun watchOf(files: WatchedFiles, label: String, ofStates: Boolean) = SaveWatch(
        files,
        ask = {
            // Asked first whether it's there, as that takes no more than seconds.
            runCatching { if (inReach()) files.newOnRomm(App.remote.client()) else null }.getOrNull()
        },
        busy = { App.jobs.list.value.any { it.label == label && (it.state == "waiting" || it.state == "running") } },
        sync = { App.syncChanged(ofStates, it) },
    )

    /** Whether a folder the user picked isn't there. */
    private fun missing(): Boolean = App.settings.run {
        val states = if (stateSyncOn) stateFolders() + platformStates().values.flatten() else emptyList()
        (saveFolders() + platformSaves().values.flatten() + appFolders().chosen.values.map(::File) + states).any { !it.isDirectory }
    }

    /** Has Android tell of changes in a set of folders. It may miss some, so they're looked at now and then too. */
    private class Folders(private val onChange: () -> Unit) {
        /** One for each folder, and whether that's one of saves: Android doesn't say in which of several something happened. */
        private val observers = HashMap<String, Pair<Boolean, FileObserver>>()
        /** Whether a folder came or went, and those that did: one made again under the same name isn't followed any more. */
        private val stale = AtomicBoolean()
        private val gone: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
        private var lookedAt = 0L

        /** Follows [folders], which are only listed again after a while or once one came or went; with true, one of saves, also how those are used. */
        fun look(folders: () -> Map<File, Boolean>) {
            val changed = stale.getAndSet(false)
            val time = SystemClock.elapsedRealtime()
            if (!changed && lookedAt > 0 && time - lookedAt < SaveWatch.ASK_MS) return
            lookedAt = time
            // Only those that went are followed anew: the rest would miss what happens meanwhile.
            val went = gone.toSet().also { gone -= it }
            val now = folders().entries.associate { it.key.path to it.value }
            observers.filter { (dir, o) -> now[dir] != o.first || dir in went }.keys.forEach { observers.remove(it)?.second?.stopWatching() }
            (now.keys - observers.keys).forEach { dir -> observers[dir] = now.getValue(dir).let { it to observe(dir, it) }.also { it.second.startWatching() } }
        }

        private fun observe(dir: String, saves: Boolean) = object : FileObserver(File(dir), if (saves) EVENTS or USES else EVENTS) {
            override fun onEvent(event: Int, path: String?) {
                if (event and USES != 0) {
                    // Listing a folder opens it as well.
                    if (path != null && event and IS_FOLDER == 0) App.saveUse.run {
                        when {
                            event and OPEN != 0 -> opened("$dir/$path")
                            event and MODIFY != 0 -> modified("$dir/$path")
                            else -> closed("$dir/$path")
                        }
                    }
                    return
                }
                // Also told of its own end, as another takes over.
                if (event and EVENTS == 0) return
                if (event and (DELETE_SELF or MOVE_SELF) != 0) gone += dir
                if (event and (DELETE_SELF or MOVE_SELF or IS_FOLDER) != 0) stale.set(true)
                // A save folder may be put in place whole.
                if (saves && path != null && event and (CLOSE_WRITE or MOVED_TO) != 0) App.saveUse.written("$dir/$path", moved = event and MOVED_TO != 0)
                onChange()
            }
        }

        fun stop() { observers.values.forEach { it.second.stopWatching() }; observers.clear() }
    }

    private const val EVENTS = FileObserver.CLOSE_WRITE or FileObserver.MOVED_TO or FileObserver.CREATE or FileObserver.DELETE or FileObserver.DELETE_SELF or FileObserver.MOVE_SELF
    /** What tells whether an emulator has read a save. */
    private const val USES = FileObserver.OPEN or FileObserver.CLOSE_NOWRITE or FileObserver.MODIFY
    /** Linux's IN_ISDIR, which FileObserver passes on without a name for it. */
    private const val IS_FOLDER = 0x40000000
}

/** Android starts the app to tell it this, and that's all it's for: the app sees to the rest as it starts. */
class StartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {}
}
