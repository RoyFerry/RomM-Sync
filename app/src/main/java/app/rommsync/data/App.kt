package app.rommsync.data

import app.rommsync.romm.FolderPullDestination
import kotlinx.coroutines.CoroutineExceptionHandler
import android.content.Context
import android.os.Build
import android.os.Environment
import app.rommsync.jobs.Jobs
import app.rommsync.romm.RommJobs
import app.rommsync.ui.AppJobs
import app.rommsync.romm.CheckStore
import app.rommsync.romm.FileSaveStore
import app.rommsync.romm.FileStateStore
import app.rommsync.romm.RemoteLibrary
import app.rommsync.romm.RommClient
import app.rommsync.romm.RommIdentity
import app.rommsync.romm.RommMatch
import app.rommsync.romm.SaveSync
import app.rommsync.romm.SaveUse
import app.rommsync.romm.StateSync
import app.rommsync.romm.WatchOutcome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException

/** The app's long-lived parts, made once when the app starts ([init]). */
object App {
    lateinit var context: Context
        private set
    lateinit var settings: AppSettings
        private set
    lateinit var jobs: Jobs
        private set
    lateinit var remote: RemoteLibrary
        private set
    lateinit var saves: SaveSync
        private set
    lateinit var states: StateSync
        private set
    /** What emulators did with the saves synced, as [app.rommsync.work.SaveWatcher] sees it. */
    val saveUse = SaveUse()
    lateinit var destination: FolderPullDestination
        private set
    lateinit var firmware: Firmware
        private set
    lateinit var extras: Extras
        private set
    lateinit var adds: AddFiles
        private set
    lateinit var deletes: GameDeletes
        private set
    lateinit var compression: Compression
        private set
    private val _apps = MutableStateFlow<List<InstalledApp>?>(null)
    /** The apps installed here that can be opened, or null until they've been looked at. */
    val apps: StateFlow<List<InstalledApp>?> get() = _apps

    /** Sees which apps are installed now. */
    fun refreshApps() { scope.launch(Dispatchers.IO) { lookAtApps() } }
    // One at a time, or an older look could end last.
    @Synchronized private fun lookAtApps() { runCatching { device.apps() }.onSuccess { _apps.value = it } }

    /** Asks GitHub for a newer version of the app: when the user says so, or once a day by itself. */
    fun lookForUpdate(quiet: Boolean = false) {
        if (quiet && !(settings.lookForUpdates.value && updates.due())) return
        scope.launch(Dispatchers.IO) { updates.look(quiet) }
    }

    /** This device's root, for the data of Android games. Only with the user's say. */
    fun root() = RootShell.here(File(context.cacheDir, "root"))
    lateinit var device: ThisDevice
        private set
    lateinit var updates: Updates
        private set
    lateinit var androidGames: AndroidBackups
        private set
    /** The last comparison as the screens show it. */
    lateinit var library: StateFlow<Library>
        private set

    /** What RomM could compress, as of the last comparison; null if it can't or isn't known to. */
    lateinit var plans: StateFlow<List<CompressPlan>?>
        private set

    /** Whether the address in use is a plain http one while that isn't allowed, so nothing can reach RomM. */
    lateinit var httpBlocked: StateFlow<Boolean>
        private set

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e -> wentWrong(e) })

    /** Work of the app's own that failed: not worth closing the app over. */
    private fun wentWrong(e: Throwable) { android.util.Log.w("RommSync", "Something the app does by itself failed", e) }

    /** Whether saves are watched, here and on RomM, to sync those that change. */
    lateinit var watching: StateFlow<Boolean>
        private set
    private fun watches() = settings.saveSyncAuto && settings.syncOnChange.value && connected() && hasStorageAccess() && saves.everSynced

    /** Whether what's played here is noted. */
    lateinit var tracking: StateFlow<Boolean>
        private set
    private fun tracks() = settings.trackPlay.value && connected() && hasStorageAccess() && hasUsageAccess()

    /** What was played here. */
    lateinit var plays: PlayLog
        private set

    /** Whether Android lets the app see which app is in front, which the user allows in its settings. */
    fun hasUsageAccess(): Boolean = context.getSystemService(android.app.AppOpsManager::class.java)
        .unsafeCheckOpNoThrow(android.app.AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), context.packageName) == android.app.AppOpsManager.MODE_ALLOWED

    /** Whether app [pkg] runs games from ROMs: as the user says, else as it calls itself a game or is known to. */
    fun runsRoms(pkg: String): Boolean = settings.playApps.value[pkg] ?: (Emulators.known(pkg) || apps.value?.any { it.pkg == pkg && it.isGame } == true)

    /** The game RomM has that app [pkg] is itself. An emulator may be backed up there as well, but isn't what's played. */
    fun gameThatIs(pkg: String): Int? = if (settings.playApps.value[pkg] == true || Emulators.known(pkg)) null else plays.places.apps[pkg]

    /** Whether the app is in view. */
    val visible = MutableStateFlow(false)

    /** Whether RomM may be reached at [url] now. */
    fun allowed(url: String): Boolean = mayUse(url, settings.allowHttp.value)

    /** Every client the app uses comes from here, so none is made for an address that isn't allowed. */
    private fun clientFor(url: String, token: String?, readTimeoutMs: Int = 120_000): RommClient {
        if (!allowed(url)) throw IOException("$url uses HTTP. Allow it in Settings.")
        return RommClient(url, token, readTimeoutMs = readTimeoutMs, beforeToken = { proof.check(RommClient.normalize(url), settings.rommServerId) })
    }

    /** Checks servers reached over http before they get the sign-in. */
    lateinit var proof: ServerProof
        private set

    /** Whether the server at the address in use couldn't show it's the user's, so nothing is sent there until they say so. */
    lateinit var doubtful: StateFlow<Boolean>
        private set

    /** [doubtful] as of now: that one follows a moment later. */
    fun inDoubt(): Boolean = settings.rommUrl?.let { it in proof.doubted.value } == true

    /** Every network connected to. Not only the main one: with a VPN on, that stays the same while the Wi-Fi under it changes. */
    private fun networks(): String {
        val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
        @Suppress("DEPRECATION") // What replaces it reports changes, a moment late.
        return cm.allNetworks.map { it.networkHandle }.sorted().joinToString(",")
    }

    private fun coverAt(url: String, path: String): ByteArray? = RommClient(url).let { api ->
        if (!allowed(url)) throw IOException("HTTP is turned off")
        try { api.resourceUrl(path)?.let { api.image(it).second } } catch (_: app.rommsync.romm.RommException) { null } catch (_: app.rommsync.romm.NotAPicture) { null }
    }

    /** The user says the server at the address in use is theirs: uses it on this network, and goes on with what waited. */
    fun trustServer() {
        val url = settings.rommUrl ?: return
        proof.confirm(url)
        opening { if (hasStorageAccess()) compare() }
    }

    /** Remembers some of RomM's covers to know it by, if an address may be used without https. */
    private fun learnServer() {
        val url = settings.rommUrl ?: return
        val server = settings.rommServerId ?: return
        if (!settings.allowHttp.value || !connected() || !allowed(url)) return
        val covers = library.value.games.mapNotNull { it.rom?.coverSmallPath }
        if (covers.isNotEmpty()) runCatching { proof.learn(url, server, covers) }
    }

    private val _signedOut = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    /** What's left to do by hand after signing out, if anything. */
    val signedOut: StateFlow<String?> get() = _signedOut

    /** Counts sign-ins begun, so what signing out left running keeps off them. */
    @Volatile private var signIns = 0
    /** Permissions asked for since the app started and not given: not asked for again each time. */
    val declined: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** Signs out, and has RomM forget this device's sign-in if it can be reached. */
    fun disconnect() {
        val url = settings.rommUrl
        val token = settings.rommToken
        val device = settings.rommDeviceId
        // Checked against what's known now, which is forgotten below.
        val server = settings.rommServerId
        val api = if (url != null && token != null && device != null && allowed(url)) RommClient(url, token, beforeToken = { proof.check(RommClient.normalize(url), server) }) else null
        val since = signIns
        declined.clear()
        _signedOut.value = null
        // What waits was meant for this server, and would go to the next one signed in to.
        jobs.list.value.filter { it.state in setOf("waiting", "running") && it.label != AppJobs.TIDY }
            // Not the one running first, or the next would start.
            .sortedByDescending { it.state == "waiting" }.forEach { jobs.cancel(it.id) }
        remote.disconnect()
        app.rommsync.ui.Pictures.forget()
        app.rommsync.ui.NoteSaves.forget()
        ShotChanges.forget()
        compression.forget()
        serverInfo.forget()
        serverLogs.forget()
        eventLog.forget()
        plays.forget()
        settings.optionalScopes = null
        scope.launch(Dispatchers.IO) {
            val gone = api != null && runCatching { api.revokeSignIn(device) }.getOrDefault(false)
            // Unless signed in again meanwhile.
            synchronized(proof) {
                if (connected() || signIns != since) return@launch
                proof.clear()
                if (!gone && token != null) _signedOut.value = "Signed out, but RomM still has this device's token. Delete it under profile > Client API tokens."
            }
        }
    }

    /** What RomM says of itself. */
    val serverInfo = ServerInfo({ remote.client().about(it) }, { settings.rommToken })

    /** RomM's log, and what was done on it. */
    val serverLogs = ServerLogs({ remote.client().logs(it) }, { settings.rommToken })
    val eventLog = EventLog({ filter, limit, offset, maxId -> remote.client().events(filter, limit, offset, maxId) }, { settings.rommToken })

    /** Whether the sign-in was approved without [scope], so asking for it is worth it. */
    fun lacks(scope: String): Boolean = settings.optionalScopes?.let { scope in OPTIONAL_SCOPES && scope !in it } == true

    /** Asks RomM to approve this device again, for every permission the app has a use for: once, not again for the next. Reading the log is only among them if it's [wanted], or was allowed before. Blocks. */
    fun askAgain(wanted: Set<String> = emptySet()) {
        val url = settings.rommUrl ?: throw IOException("Not signed in")
        if (!allowed(url)) throw IOException("$url uses HTTP. Allow it in Settings.")
        // Of a sign-in that came to nothing: this one is at the addresses there are.
        pending = null
        // Not a stranger's page to approve at.
        proof.check(RommClient.normalize(url), settings.rommServerId)
        RommIdentity.leftOut = if (LOGS_SCOPE in wanted || settings.optionalScopes?.contains(LOGS_SCOPE) == true) emptySet() else setOf(LOGS_SCOPE)
        remote.startPairing(url)
    }

    /** [askAgain] was approved: notes what was allowed, and has RomM forget the sign-in there was [before] unless something still uses it. */
    fun approvedAgain(before: String?, device: String?) {
        // Someone who isn't an admin can't allow it all, and RomM lets them leave some out.
        settings.optionalScopes = remote.granted?.intersect(OPTIONAL_SCOPES) ?: (OPTIONAL_SCOPES - RommIdentity.leftOut)
        val url = settings.rommUrl ?: return
        if (before == null || before == settings.rommToken || jobs.list.value.any { it.state in setOf("waiting", "running") }) return
        scope.launch(Dispatchers.IO) { runCatching { clientFor(url, before).revokeSignIn(device) } }
    }

    /**
     * Allows plain http or stops it, from now on. Stopped, what's under way over http is cancelled;
     * allowed, the app compares if it hasn't yet.
     */
    fun allowHttp(on: Boolean) {
        if (settings.allowHttp.value == on) return
        settings.setAllowHttp(on)
        if (!on) {
            if (remote.connection.value.pairing?.verifyUrl?.let { !allowed(it) } == true) remote.cancelPairing()
            // Also when https is in use now: a transfer keeps the address it began with.
            if (listOfNotNull(settings.homeUrl, settings.awayUrl, settings.rommUrl).any { !allowed(it) }) jobs.list.value.filter { it.state in setOf("waiting", "running") }.forEach { jobs.cancel(it.id) }
        }
        if (connected()) opening {
            resolveAddress()
            if (reachable() && hasStorageAccess() && settings.compared && remote.report.value == null) compare(quiet = true)
        }
    }

    /** Whether there's a sign-in, at an address that may be used. */
    fun reachable(): Boolean = connected() && settings.rommUrl?.let(::allowed) == true

    val deviceName: String get() = Build.MODEL ?: "Android"

    /** Every local save or state replaced or removed is copied here first; the newest few of each are kept (see [AppSettings.keepBackups]). */
    val backups: File get() = File(Environment.getExternalStorageDirectory(), "RomM Sync/Backups")

    /** Copies of the patch files picked, until the page of the game they were picked for is closed. */
    val patches: File get() = File(context.cacheDir, "patches")
    /** Where pictures picked to be added to a game's screenshots are kept until they are. */
    val pickedShots: File get() = File(context.cacheDir, "picked-screenshots")

    /** Deletes them, but for [keep], unless a Job may still need one: then the next time does. */
    fun tidyPatches(keep: List<File>) {
        val folders = keep.map { it.parentFile }
        if (jobs.list.value.any { it.label == RommJobs.PATCH && (it.state == "waiting" || it.state == "running") }) return
        // Listed now, so that one picked from here on isn't among them.
        val old = patches.listFiles()?.filter { it !in folders }.orEmpty()
        if (old.isNotEmpty()) scope.launch(Dispatchers.IO) { old.forEach { it.deleteRecursively() } }
    }

    /** Copies of the firmware files picked, until they're uploaded. */
    val pickedFirmware: File get() = File(context.cacheDir, "firmware")

    fun init(context: Context) {
        if (this::context.isInitialized) return
        this.context = context.applicationContext
        val version = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "0"
        RommIdentity.name = "RomM Sync"
        RommIdentity.version = version
        // For writing notes, and for firmware.
        RommIdentity.extraScopes = listOf("roms.user.write", "firmware.read", "firmware.write", LOGS_SCOPE)
        settings = AppSettings(context)
        proof = ServerProof(File(context.filesDir, "server-proof.json"), ::networks, ::coverAt, { answers(it) })
        jobs = Jobs().apply { keepHistoryIn(File(context.filesDir, "jobs.json")) { Updates.installed(it, version) } }
        destination = FolderPullDestination(settings::roots)
        remote = RemoteLibrary(
            settings, settings::roots, destination, FileHashCache(File(context.filesDir, "hashes.json")), jobs,
            context.cacheDir, deviceName, version, client = { url, token -> clientFor(url, token) }, gamesAlone = true, recomps = { r, rom -> extras.recomps(r, rom) }, loose = { r, rom -> extras.loose(r, rom) },
            pushed = { platform, name -> compression.uploaded(platform, name) }, checks = CheckStore(File(context.filesDir, "checks.json")),
        )
        firmware = Firmware(jobs, remote::generationNow, remote::client, destination::rootFor)
        extras = Extras(jobs, remote::generationNow, remote::client, settings::roots, destination::rootFor, settings::extraOwners, settings::setExtraOwner, remote::updated, remote::rom, compare = { remote.refresh(quiet = true) }, replacing = { settings.replacing }, setReplacing = { settings.replacing = it })
        deletes = GameDeletes(jobs, remote::generationNow, remote::client, settings::roots, remote::rom) { remote.refresh(quiet = true) }
        compression = Compression(
            jobs, File(context.filesDir, "compression.json"), settings::rommServerId, { Converter.Of(remote.client()) }, { settings.compressUploads.value },
            { remote.refresh(quiet = true) }, CoroutineScope(SupervisorJob() + Dispatchers.IO), visible = visible,
        )
        device = ThisDevice(this.context)
        updates = Updates(context.getString(app.rommsync.R.string.updates_from), context.packageName, version, jobs, File(context.cacheDir, "update"), settings, device::checkUpdate, device::install, profiles = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
        androidGames = AndroidBackups(
            jobs, remote::generationNow, remote::client, device, { if (settings.androidRoot.value) root() else null },
            File(context.cacheDir, "android"), backups, { remote.refresh(quiet = true) },
        )
        saves = SaveSync(
            remote, settings::saveFolders, settings, FileSaveStore(File(context.filesDir, "save-sync.json")), jobs, backups, deviceName, version,
            volumes = settings::volumes, staging = File(context.cacheDir, "save-staging"), keepBackups = settings::keepBackups,
            platformFolders = settings::platformSaves, appFolders = settings::appFolders,
            // With this app in view, the game isn't.
            use = saveUse, playing = { !visible.value && app.rommsync.work.PlayWatcher.running == it },
        )
        states = StateSync(remote, settings::stateFolders, settings, FileStateStore(File(context.filesDir, "state-sync.json")), jobs, backups, keepBackups = settings::keepBackups, platformFolders = settings::platformStates)
        adds = AddFiles(
            jobs, destination::rootFor, { remote.report.value }, { remote.recentReport(it, 0) }, { upload(it) }, extras, saves::placesFor, saves::place,
            { saves.sync() }, { settings.warnOfMove.value },
        )
        library = combine(remote.report, settings.ignored, remote.details, _apps, settings.accepted) { r, ignored, _, apps, accepted -> if (r == null) Library.EMPTY else Library.of(r, ignored, apps.orEmpty(), accepted, remote::rom).also { l ->
            // Worked out here, as Home would otherwise do it on the main thread.
            java.time.LocalDate.now().let { l.randomPick(it.toEpochDay(), settings.randomFrom.value); l.anniversaries(it) }
        } }
            .stateIn(scope, SharingStarted.Eagerly, Library.EMPTY)
        plans = combine(library, compression.conversion, compression.tried) { l, c, tried -> c?.let { Compression.plans(it, l.platforms, l.roms, tried) } }
            .stateIn(scope, SharingStarted.Eagerly, null)
        // Looked at again as one is installed, or a backup of one ends.
        scope.launch(Dispatchers.IO) { jobs.history.map { h -> h.filter { it.label == AppJobs.RESTORE || it.label == AppJobs.BACK_UP }.maxOfOrNull { it.endedAt } }.distinctUntilChanged().collect { lookAtApps() } }
        scope.launch(Dispatchers.IO) {
            // Also once a game is matched here, which an upload may have waited for.
            library.map { l -> l.at to l.roms.count { it.identified } }.distinctUntilChanged().collect { (at, _) -> if (at > 0 && connected()) library.value.let { l -> compression.compared(l.platforms, l.roms) } }
        }
        // Storage access is given outside the app, so it's looked at as the app comes back.
        watching = combine(settings.syncAuto, settings.syncOnChange, remote.connection, saves.state, visible) { _, _, _, _, _ -> watches() }
            .stateIn(scope, SharingStarted.Eagerly, watches())
        plays = PlayLog(File(context.filesDir, "plays.json")) { if (settings.rommToken == null) null else "${settings.rommServerId}|${settings.rommUser}" }
        tracking = combine(settings.trackPlay, remote.connection, visible) { _, _, _ -> tracks() }.stateIn(scope, SharingStarted.Eagerly, tracks())
        // With nobody looking there's time, and what's watched waits for it.
        if (connected()) compression.resume() else if (settings.signInUnread) scope.launch(Dispatchers.IO) { if (awaitSignIn(5 * 60_000)) compression.resume() }
        _address.value = settings.rommUrl
        httpBlocked = combine(_address, settings.allowHttp) { url, allow -> url != null && !mayUse(url, allow) }
            .stateIn(scope, SharingStarted.Eagerly, settings.rommUrl?.let { !mayUse(it, settings.allowHttp.value) } ?: false)
        doubtful = combine(_address, proof.doubted, settings.allowHttp) { url, doubted, allow -> url != null && url in doubted && mayUse(url, allow) }.stateIn(scope, SharingStarted.Eagerly, false)
        scope.launch(Dispatchers.IO) { library.collect { if (it.at > 0) learnServer() } }
        // Pairing finishes when it's approved in RomM: the addresses given at sign-in are stored then.
        scope.launch(Dispatchers.IO) { remote.connection.collect { if (it.connected && it.pairing == null && pending != null && remote.generationNow() != pendingSince) runCatching { applyPending() } } }
        // Nothing can be using one yet.
        val leftovers = Leftovers(File(context.cacheDir, "leftovers")).apply { setAside(listOf(patches, pickedShots, pickedFirmware, File(context.cacheDir, "root"))) }
        jobs.run(AppJobs.TIDY, quiet = true) {
            remote.sweep()
            leftovers.delete()
            // What a backup or restore cut short left: maybe gigabytes. Those are Jobs too, so none is at it now.
            File(context.cacheDir, "android").deleteRecursively()
            File(context.cacheDir, "update").deleteRecursively()
            app.rommsync.ui.Pictures.trim()
            null
        }
    }

    /**
     * Picks the address to use, by the address mode: in Automatic, the home one if RomM answers
     * there within a couple of seconds, else the away one. Blocks; run it off the main thread.
     * Returns the address chosen, or null if neither answers. Home and Away are used unasked.
     */
    fun resolveAddress(): String? {
        val s = settings
        val asked = resolves.incrementAndGet()
        val home = s.homeUrl
        val away = s.awayUrl
        val answering = when (s.addressMode) {
            AddressMode.HOME -> home
            AddressMode.AWAY -> away
            AddressMode.AUTO -> listOfNotNull(home, away).firstOrNull { isThisServer(it) }
        }
        if (connected()) {
            // With one address to use, nothing has asked yet whose server is there.
            if (s.addressMode != AddressMode.AUTO && answering != null && allowed(answering)) runCatching { proof.check(answering, s.rommServerId) }
            listOfNotNull(home, away).filter { it in proof.doubted.value && !answers(it) }.forEach(proof::undoubt)
        }
        // One that answers but may be a stranger's is shown as such, for the user to say.
        val chosen = answering ?: listOfNotNull(home, away).firstOrNull { it in proof.doubted.value }
        // Asking takes seconds: one begun since (another mode picked, say) has the say instead.
        synchronized(resolves) {
            if (resolves.get() != asked) return s.rommUrl
            chosen?.let { s.useAddress(it) }
            _address.value = s.rommUrl
        }
        return chosen
    }

    /** Counts [resolveAddress]'s runs, so only the latest sets the address. */
    private val resolves = java.util.concurrent.atomic.AtomicInteger()

    private val _connecting = kotlinx.coroutines.flow.MutableStateFlow(0)
    /** Above 0 while the app, just opened, looks for RomM and then starts what it does by itself. */
    val connecting: StateFlow<Int> get() = _connecting

    /** Runs [start], the app's own work on opening, in the background; it counts as [connecting] from now until it's done. */
    fun opening(start: () -> Unit) {
        _connecting.update { it + 1 }
        Thread { try { start() } catch (e: Exception) { wentWrong(e) } finally { _connecting.update { it - 1 } } }.start()
    }

    /** Uses the home address, the away one, or whichever answers, from now on. */
    fun switchTo(mode: AddressMode) {
        settings.addressMode = mode
        scope.launch(Dispatchers.IO) { resolveAddress() }
    }

    /**
     * Whether RomM answers at [url] and takes this app's sign-in there: an address now leading to some
     * other RomM (an old server at the old home address, say) isn't used. Blocks.
     */
    fun isThisServer(url: String, timeoutMs: Int = 2500): Boolean {
        if (!answers(url, timeoutMs)) return false
        val token = settings.rommToken ?: return true
        return runCatching { clientFor(url, token, readTimeoutMs = 10_000).me().username == settings.rommUser || settings.rommUser == null }.getOrDefault(false)
    }

    /**
     * The address [typed] means: as given with a scheme; without one, https if RomM answers there,
     * else http (RomM's own default) if that's allowed. Null if it isn't an address. Blocks.
     */
    fun addressFor(typed: String): String? {
        val t = typed.trim().takeIf { it.isNotEmpty() } ?: return null
        if (t.contains("://")) return runCatching { RommClient.normalize(t) }.getOrNull()
        val https = runCatching { RommClient.normalize("https://$t") }.getOrNull() ?: return null
        return if (!settings.allowHttp.value || answers(https, 3000)) https else runCatching { RommClient.normalize("http://$t") }.getOrNull()
    }

    /** Addresses given at sign-in, applied once it succeeds (pairing finishes later, when approved). */
    @Volatile private var pending: Pair<String?, String?>? = null
    /** The connection's generation as those were given: an earlier sign-in turning up meanwhile isn't the one they're for. */
    @Volatile private var pendingSince = 0
    /** Whether that sign-in is one approved in RomM, not a token the user made. */
    @Volatile private var paired = false
    private val _addressNote = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    /** Why an address given at sign-in wasn't kept, if one wasn't. */
    val addressNote: StateFlow<String?> get() = _addressNote

    /**
     * Signs in at whichever of [home] and [away] answers, home first: with [token], or by pairing when
     * it's null. The addresses are stored only once sign-in succeeds. Blocks.
     */
    fun signIn(home: String?, away: String?, token: String?) {
        val all = listOfNotNull(home, away).distinct()
        require(all.isNotEmpty()) { "Give RomM's address" }
        all.firstOrNull { !allowed(it) }?.let { throw IOException("$it uses HTTP. Use an https address or turn on Allow HTTP.") }
        val url = all.firstOrNull { answers(it, 4000) } ?: throw IOException(
            "RomM doesn't answer at ${all.joinToString(" or ")}" + if (settings.allowHttp.value) "" else ". If your server has no https, turn on Allow HTTP.",
        )
        // The user typed these just now, on this network.
        synchronized(proof) { signIns++; all.forEach { proof.confirm(it) } }
        paired = token == null
        _signedOut.value = null
        RommIdentity.leftOut = OPTIONAL_SCOPES
        pendingSince = remote.generationNow()
        pending = home to away
        _addressNote.value = null
        if (token != null) {
            remote.connectWithToken(url, token)
            applyPending()
        } else {
            // With the sign-in there was found after all, there's none these are for.
            if (remote.startPairing(url).pairing == null) pending = null
        }
    }

    /**
     * The pairing page at each address given at sign-in, home first: the phone or browser approving
     * it may only reach one of them (over a VPN, say). [verifyUrl] is the page at the address in use.
     */
    fun pairingLinks(verifyUrl: String): List<Pair<String, String>> {
        val (home, away) = pending ?: (settings.homeUrl to settings.awayUrl)
        val all = listOfNotNull(home?.let { "home" to it }, away?.let { "away" to it })
        val base = all.filter { verifyUrl.startsWith(it.second.trimEnd('/') + "/") }.maxByOrNull { it.second.trimEnd('/').length } ?: return listOf("" to verifyUrl)
        val path = verifyUrl.removePrefix(base.second.trimEnd('/'))
        return all.map { (where, url) -> where to url.trimEnd('/') + path }.distinctBy { it.second }
    }

    /** Stores the addresses given at sign-in; the one not signed in at only if it's the same server, or can't be checked now. */
    @Synchronized
    private fun applyPending() {
        val (home, away) = pending ?: return
        pending = null
        val now = settings.rommUrl ?: return
        settings.optionalScopes = if (paired) emptySet() else null
        val kept = listOfNotNull(home, away).filter { u ->
            u == now || !answers(u) || isThisServer(u).also { same -> if (!same) _addressNote.value = "Not saved: your sign-in doesn't work at $u" }
        }
        settings.homeUrl = home?.takeIf { it in kept }
        settings.awayUrl = away?.takeIf { it in kept }
        if (settings.homeUrl == null && settings.awayUrl == null) settings.homeUrl = now
        settings.addressMode = AddressMode.AUTO
        settings.useAddress(now)
        _address.value = now
    }

    private val _address = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    /** The address in use, as last chosen. */
    val address: StateFlow<String?> get() = _address

    /** Whether RomM's heartbeat answers at [url] quickly. */
    fun answers(url: String, timeoutMs: Int = 2500): Boolean = allowed(url) && runCatching {
        val c = java.net.URI(url.trimEnd('/') + "/api/heartbeat").toURL().openConnection() as java.net.HttpURLConnection
        c.connectTimeout = timeoutMs
        c.readTimeout = timeoutMs
        c.instanceFollowRedirects = false
        try {
            // RomM's heartbeat, not any page that answers (a captive portal's, say).
            c.responseCode in 200..299 && c.inputStream.use { it.readStart(64 * 1024) }.decodeToString().contains("\"SYSTEM\"")
        } finally { c.disconnect() }
    }.getOrDefault(false)

    fun hasStorageAccess(): Boolean = Environment.isExternalStorageManager()

    fun connected(): Boolean = remote.connected()

    /** Whether there's a sign-in. One the Keystore can't open yet, as may be just after a restart, is waited for up to [ms]. Blocks. */
    fun awaitSignIn(ms: Long = 30_000): Boolean {
        val until = android.os.SystemClock.elapsedRealtime() + ms
        while (!settings.readSignIn() && android.os.SystemClock.elapsedRealtime() < until) Thread.sleep(1_000)
        return remote.lookAgain()
    }

    /**
     * Compares with RomM, unless a comparison is already waiting or running. After a [change] to what's
     * compared, one that's running may have missed it, so another follows it. A [quiet] one is listed
     * afterwards only if it failed.
     */
    fun compare(quiet: Boolean = false, change: Boolean = false): Long? = synchronized(queueing) {
        if (!connected()) return null
        jobs.list.value.firstOrNull { it.label == RommJobs.COMPARE && (it.state == "waiting" || (it.state == "running" && !change)) }?.let { return it.id }
        settings.compared = true
        remote.refresh(quiet)
    }

    /** Reads the games that takes to tell whether they're the same as RomM's, unless that's already waiting or running. */
    fun checkFiles(): Long? = synchronized(queueing) {
        if (jobs.list.value.any { it.label == RommJobs.CHECK && it.state in setOf("waiting", "running") }) null else remote.check()
    }

    /** Held to look for a Job and queue one if there's none, so two at once don't both. Not over anything slow. */
    private val queueing = Any()

    /** The Job downloading each game, by the connection it's of and its RomM id. */
    private val downloads = java.util.concurrent.ConcurrentHashMap<Pair<Int, Int>, Long>()

    /** Downloads games from RomM, but for those already on their way, or maybe here since the last comparison. */
    fun download(romIds: List<Int>, leaveOut: Set<Int> = emptySet()): Long? = synchronized(queueing) {
        val gen = remote.generationNow()
        val now = jobs.list.value
        val known = (now + jobs.history.value).associateBy { it.id }
        val wanted = romIds.distinct().filter { id ->
            val job = downloads[gen to id]?.let(known::get)
            job == null || !(job.state in setOf("waiting", "running") || job.uncompared(now, library.value.at, remote.report.value?.at ?: 0))
        }
        if (wanted.isEmpty()) return null
        val job = remote.pull(wanted, leaveOut)
        wanted.forEach { downloads[gen to it] = job }
        job
    }

    /** The Jobs downloading what was chosen along with a game, by the game's. */
    private val along = java.util.concurrent.ConcurrentHashMap<Long, List<Long>>()

    /** Downloads what was chosen of RomM's files for [g]: the game itself, if [game], and [extras], out of the ROM's files that aren't the game, [all] (by id). [games] are all of its platform's. */
    fun download(g: GameItem, game: Boolean, extras: List<ExtraItem>, all: Set<Int>, games: List<GameItem>) {
        val rom = g.rom ?: return
        scope.launch(Dispatchers.IO) {
            // A game that is a folder brings those that would go into that folder itself: once it's there,
            // or they are, the other couldn't be put there.
            val whole = game && rom.isFolder && rom.gameFile == null
            val with = if (whole) extras.filterNot { runCatching { this@App.extras.shared(g, it) }.getOrDefault(true) } else emptyList()
            val job = if (game) download(listOf(rom.id), if (whole) all - with.mapNotNull { it.remote?.id }.toSet() else emptySet()) else null
            // Already on its way, maybe without them.
            val rest = (if (job == null) extras else extras - with.toSet()).map { this@App.extras.download(g, it, games) }
            if (job != null) along[job] = rest
        }
    }

    /** Cancels the download [job] of a game, and of what was chosen along with it. */
    fun cancelDownload(job: Long) {
        along.remove(job)?.forEach { if (jobs.stateOf(it) in setOf("waiting", "running")) jobs.cancel(it) }
        jobs.cancel(job)
    }

    /** The Job last started to download RomM's game [romId], if one was since the app started. */
    fun downloadOf(romId: Int): Long? = downloads[remote.generationNow() to romId]

    /** Whether Job [job] downloads just the one game, so that cancelling it stops no other. */
    fun downloadsOne(job: Long): Boolean = downloads.values.count { it == job } == 1

    /** The Job uploading each game sent from its page, by path. */
    private val uploads = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** Uploads one game to RomM, unless it's already on its way. */
    fun upload(path: String): Long {
        uploads[path]?.takeIf { jobs.stateOf(it) in setOf("waiting", "running") }?.let { return it }
        return remote.push(listOf(path)).also { uploads[path] = it }
    }

    /** The Job last started to upload the game at [path] from its page, if one was since the app started. */
    fun uploadOf(path: String): Long? = uploads[path]

    /** Syncs saves, and save states when that's on. Returns the Jobs started. */
    fun syncAll(): List<Long> = buildList {
        add(saves.sync())
        if (settings.stateSyncOn) add(states.sync())
    }

    /** Syncs by itself, if that's on and a sync was once run by hand. */
    fun autoSync(resolve: Boolean = true): List<Long> {
        if (!hasStorageAccess() || !connected() || !settings.saveSyncAuto) return emptyList()
        if (resolve) resolveAddress()
        if (!reachable() || inDoubt()) return emptyList()
        return buildList {
            if (saves.everSynced) add(saves.sync(auto = true))
            if (settings.stateSyncOn && states.everSynced) add(states.sync(auto = true))
        }
    }

    /** Whether RomM can be used now. If it doesn't answer where it last did, the other address is tried. Blocks. */
    fun inReach(): Boolean {
        fun answering() = reachable() && !inDoubt() && settings.rommUrl?.let { answers(it) } == true
        return answering() || (resolveAddress() != null && answering())
    }

    /** Syncs saves, or with [ofStates] save states, as those at [changed] here or something on RomM changed, and waits for that. */
    suspend fun syncChanged(ofStates: Boolean, changed: Set<String>): WatchOutcome {
        if (!inReach()) return WatchOutcome.OFFLINE
        val compared = remote.report.value?.at
        val outcome = syncOnce(ofStates, comparedMs = 60 * 60_000L)
        // A game added since that comparison isn't known by it.
        val unmatched = if (ofStates) states.state.value.unmatched else saves.state.value.unmatched
        val stale = compared != null && remote.report.value?.at == compared
        return if (outcome in setOf(WatchOutcome.DONE, WatchOutcome.HELD) && stale && unmatched.any { it.path in changed }) syncOnce(ofStates, comparedMs = 0) else outcome
    }

    private suspend fun syncOnce(ofStates: Boolean, comparedMs: Long): WatchOutcome {
        val id = if (ofStates) states.sync(auto = true, comparedMs = comparedMs) else saves.sync(auto = true, comparedMs = comparedMs)
        jobs.list.first { l -> l.none { it.id == id && it.state in setOf("waiting", "running") } }
        return when (jobs.stateOf(id) ?: jobs.history.value.firstOrNull { it.id == id }?.state) {
            "failed" -> WatchOutcome.FAILED
            // The user cancelled it: it isn't started again for the same change.
            "cancelled" -> WatchOutcome.DONE
            // Some may have failed all the same.
            else -> (if (ofStates) states.state.value.report else saves.state.value.report).let { r ->
                if ((r?.failed ?: 0) > 0) WatchOutcome.FAILED else if ((r?.held ?: 0) > 0) WatchOutcome.HELD else WatchOutcome.DONE
            }
        }
    }

    /** Matches a game RomM has with [match], and shows its new details at once. Carries on if what asked for it goes away. */
    suspend fun match(romId: Int, match: RommMatch, cover: String?) = scope.async(Dispatchers.IO) {
        val gen = remote.generationNow()
        remote.updated(remote.client(gen).matchRom(romId, match, cover), gen)
    }.await()
}
