package app.rommsync.data

import android.content.Context
import android.os.Environment
import android.os.storage.StorageManager
import app.rommsync.romm.AppFolders
import app.rommsync.romm.FolderSaves
import app.rommsync.romm.RommSettings
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

enum class AddressMode { AUTO, HOME, AWAY }

/** The app's look: as Android has it, or always the one. */
enum class ThemeMode { AUTO, LIGHT, DARK }

/** For reading RomM's log. An older RomM doesn't know it, so it's asked for only when that's wanted. */
const val LOGS_SCOPE = "logs.read"

/** Permissions asked for only when something needs them: adding platforms and changing RomM's settings, starting scans, and reading its log. */
val OPTIONAL_SCOPES = setOf("platforms.write", "tasks.run", LOGS_SCOPE)

/** Whether RomM may be reached at [url]: over https, or over anything else only when HTTP is allowed. */
fun mayUse(url: String, allowHttp: Boolean): Boolean = allowHttp || url.trim().startsWith("https://", ignoreCase = true)

/**
 * What the app remembers: the RomM connection (as the shared romm module wants it) and the
 * device's folders. ROM folders the user hasn't set are found: `ROMs` on every volume. Those with
 * saves and save states never are.
 */
class AppSettings(private val context: Context) : RommSettings, UpdateMemory {
    private val prefs = context.getSharedPreferences("rommsync", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }
    private val listOf = ListSerializer(String.serializer())
    private val mapOf = MapSerializer(String.serializer(), String.serializer())

    private fun str(key: String): String? = prefs.getString(key, null)
    private fun put(key: String, value: String?) = prefs.edit().apply { if (value == null) remove(key) else putString(key, value) }.apply()

    // ------------------------------------------------------------------ addresses

    /** RomM's address on the home network (a LAN address such as http://192.168.1.20:8080/), and away from it (over a VPN such as Tailscale). */
    var homeUrl: String?
        get() = str("homeUrl")
        set(v) { put("homeUrl", v?.let(::norm)); _addresses.value = homeUrl to awayUrl }
    var awayUrl: String?
        get() = str("awayUrl")
        set(v) { put("awayUrl", v?.let(::norm)); _addresses.value = homeUrl to awayUrl }

    private val _addresses by lazy { kotlinx.coroutines.flow.MutableStateFlow(homeUrl to awayUrl) }
    /** The home and away addresses, for screens to follow as they change. */
    val addresses: kotlinx.coroutines.flow.StateFlow<Pair<String?, String?>> get() = _addresses

    /** Which address to use: [AddressMode.AUTO] tries the home one first. */
    var addressMode: AddressMode
        get() = runCatching { AddressMode.valueOf(str("addressMode") ?: "AUTO") }.getOrDefault(AddressMode.AUTO)
        set(v) { put("addressMode", v.name); _mode.value = v }

    private val _mode by lazy { kotlinx.coroutines.flow.MutableStateFlow(addressMode) }
    /** [addressMode], for screens to follow: both the top bar and Settings change it. */
    val mode: kotlinx.coroutines.flow.StateFlow<AddressMode> get() = _mode

    private val _allowHttp by lazy { kotlinx.coroutines.flow.MutableStateFlow(prefs.getBoolean("allowHttp", false)) }
    /** Whether RomM may be reached over plain http, which sends the sign-in readable to others on the network. Off until turned on. App.allowHttp changes it. */
    val allowHttp: kotlinx.coroutines.flow.StateFlow<Boolean> get() = _allowHttp
    internal fun setAllowHttp(on: Boolean) { prefs.edit().putBoolean("allowHttp", on).apply(); _allowHttp.value = on }

    private fun norm(u: String): String? = u.trim().takeIf { it.isNotEmpty() }?.let { runCatching { app.rommsync.romm.RommClient.normalize(it) }.getOrNull() }

    private fun known(u: String?): Boolean = u != null && (u == homeUrl || u == awayUrl)

    /** The address in use: the one last found to answer (see App.resolveAddress), else the home one, else the away one. */
    override var rommUrl: String?
        get() = str("url")?.takeIf { known(it) } ?: homeUrl ?: awayUrl ?: str("url")
        set(v) {
            // Against the address in use, not the first one signed in at, which may have been edited since.
            val server = rommServerId?.takeIf { sameServer(rommUrl, v) }
            if (v != null && !known(v)) {
                // A server the addresses don't name: it becomes the only one.
                homeUrl = v
                awayUrl = null
            }
            if (v != null) put("serverId", server ?: v)
            put("url", v)
        }

    override fun sameServer(a: String?, b: String?): Boolean = a == b || (known(a) && known(b))

    /**
     * Which server the sync records belong to: the address first signed in at. It stays the same
     * when an address is edited later (Settings checks an edited address is the same server), so
     * editing one doesn't make Save Sync start over.
     */
    override val rommServerId: String?
        get() = str("serverId") ?: homeUrl ?: rommUrl

    /** Uses [url] (one of the addresses) from now on. */
    fun useAddress(url: String) { if (known(url)) put("url", url) }
    override var rommToken: String?
        get() = token
        set(v) = synchronized(tokenLock) { storeToken(v); token = v }
    private val tokenLock = Any()

    /** Whether there's a sign-in that couldn't be read: the Keystore may be busy, as just after a restart. */
    val signInUnread: Boolean get() = token == null && prefs.contains("sealedToken")

    /** Tries again to read the sign-in, which can take a moment. True unless there's one that still can't be. */
    fun readSignIn(): Boolean = synchronized(tokenLock) {
        // Not while it's being changed: a sign-out meanwhile would be undone.
        if (signInUnread) token = readToken()
        !signInUnread
    }

    /** In memory once read: it's asked for all the time, and the Keystore is slow. */
    @Volatile private var token: String? = readToken()

    /** The token, sealed; earlier versions kept it as it is, and it's sealed the first time this one runs. */
    private fun readToken(): String? {
        str("sealedToken")?.let { sealed -> return Sealed.open(sealed) }
        return str("token")?.also(::storeToken)
    }

    private fun storeToken(v: String?) {
        val sealed = v?.let { runCatching { Sealed.seal(it) }.onFailure { e -> android.util.Log.w("RommSync", "The Keystore can't be used: ${e.javaClass.simpleName}") }.getOrNull() }
        // A few devices' Keystores don't work: there it's kept as it is, in the app's own storage, rather than not at all.
        prefs.edit().apply {
            if (sealed == null) remove("sealedToken") else putString("sealedToken", sealed)
            if (v == null || sealed != null) remove("token") else putString("token", v)
        }.apply()
    }

    private val _androidRoot by lazy { kotlinx.coroutines.flow.MutableStateFlow(prefs.getBoolean("androidRoot", false)) }
    /** Whether Android games are backed up and restored with root. */
    val androidRoot: kotlinx.coroutines.flow.StateFlow<Boolean> get() = _androidRoot
    /** Whether the user has said if root may be used, one way or the other. */
    var androidRootAsked: Boolean
        get() = prefs.getBoolean("androidRootAsked", false)
        set(v) { prefs.edit().putBoolean("androidRootAsked", v).apply() }
    fun setAndroidRoot(on: Boolean) { prefs.edit().putBoolean("androidRoot", on).putBoolean("androidRootAsked", true).apply(); _androidRoot.value = on }

    /**
     * Which of [OPTIONAL_SCOPES] the sign-in was approved with, as far as the app asked. Null for one from
     * before they were optional, or a token the user made: those have what they have.
     */
    var optionalScopes: Set<String>?
        get() = prefs.getStringSet("optionalScopes", null)?.toSet()
        set(v) { prefs.edit().apply { if (v == null) remove("optionalScopes") else putStringSet("optionalScopes", v) }.apply() }
    override var rommUser: String?
        get() = str("user")
        set(v) = put("user", v)
    override var rommFolders: Map<String, String>
        get() = str("folders")?.let { runCatching { json.decodeFromString(mapOf, it) }.getOrNull() } ?: emptyMap()
        set(v) = put("folders", json.encodeToString(mapOf, v))
    override var rommDeviceId: String?
        get() = str("deviceId")
        set(v) = put("deviceId", v)
    override var saveSyncAuto: Boolean
        get() = prefs.getBoolean("saveSyncAuto", true)
        set(v) { prefs.edit().putBoolean("saveSyncAuto", v).apply(); _syncAuto.value = v }

    private val _syncAuto by lazy { kotlinx.coroutines.flow.MutableStateFlow(saveSyncAuto) }
    /** [saveSyncAuto], to follow. */
    val syncAuto: kotlinx.coroutines.flow.StateFlow<Boolean> get() = _syncAuto

    private val _syncOnChange by lazy { kotlinx.coroutines.flow.MutableStateFlow(prefs.getBoolean("syncOnChange", true)) }
    /** Whether a save changed here or on RomM is synced right then, where [saveSyncAuto] is on. */
    val syncOnChange: kotlinx.coroutines.flow.StateFlow<Boolean> get() = _syncOnChange
    fun setSyncOnChange(on: Boolean) { prefs.edit().putBoolean("syncOnChange", on).apply(); _syncOnChange.value = on }

    private val _syncEvery by lazy { kotlinx.coroutines.flow.MutableStateFlow(prefs.getInt("syncEvery", 6 * 60)) }
    /** How many minutes apart the scheduled syncs are, where [saveSyncAuto] is on; 0 for none. */
    val syncEvery: kotlinx.coroutines.flow.StateFlow<Int> get() = _syncEvery
    fun setSyncEvery(minutes: Int) { prefs.edit().putInt("syncEvery", minutes).apply(); _syncEvery.value = minutes }
    override val rommClientId: String
        get() = str("clientId") ?: synchronized(this) { str("clientId") ?: UUID.randomUUID().toString().also { put("clientId", it) } }

    /** Whether save states sync along with saves. */
    var stateSyncOn: Boolean
        get() = prefs.getBoolean("stateSyncOn", true)
        set(v) = prefs.edit().putBoolean("stateSyncOn", v).apply()

    private val _trackPlay by lazy { kotlinx.coroutines.flow.MutableStateFlow(prefs.getBoolean("trackPlay", false)) }
    /** Whether RomM is told what's played here, and for how long. */
    val trackPlay: kotlinx.coroutines.flow.StateFlow<Boolean> get() = _trackPlay
    fun setTrackPlay(on: Boolean) { prefs.edit().putBoolean("trackPlay", on).apply(); _trackPlay.value = on }

    private val _sendShots by lazy { kotlinx.coroutines.flow.MutableStateFlow(prefs.getBoolean("sendShots", false)) }
    /** Whether screenshots taken in a game go to RomM, where [trackPlay] is on. */
    val sendShots: kotlinx.coroutines.flow.StateFlow<Boolean> get() = _sendShots
    fun setSendShots(on: Boolean) { prefs.edit().putBoolean("sendShots", on).apply(); _sendShots.value = on }

    private val _playApps by lazy { kotlinx.coroutines.flow.MutableStateFlow(prefs.getStringSet("playApps", null).orEmpty().associate { it.drop(1) to it.startsWith("+") }) }
    /** What the user said of whether an app, by its package, runs ROMs; the others are told by what they are. */
    val playApps: kotlinx.coroutines.flow.StateFlow<Map<String, Boolean>> get() = _playApps
    fun setPlayApp(pkg: String, on: Boolean) {
        val now = _playApps.value + (pkg to on)
        prefs.edit().putStringSet("playApps", now.map { (p, runs) -> (if (runs) "+" else "-") + p }.toSet()).apply()
        _playApps.value = now
    }

    private val _widgets by lazy { kotlinx.coroutines.flow.MutableStateFlow(HomeWidgets.of(str("widgetOrder"), prefs.getStringSet("widgetsHidden", null).orEmpty())) }
    /** Which widgets Home has, and in what order. */
    val widgets: kotlinx.coroutines.flow.StateFlow<HomeWidgets> get() = _widgets
    fun setWidgets(v: HomeWidgets) {
        prefs.edit().putStringSet("widgetsHidden", v.hidden.map { it.name }.toSet()).apply()
        put("widgetOrder", if (v.own) v.order.joinToString(",") { it.name } else null)
        _widgets.value = v
    }

    private val _theme by lazy { kotlinx.coroutines.flow.MutableStateFlow(runCatching { ThemeMode.valueOf(str("theme") ?: "AUTO") }.getOrDefault(ThemeMode.AUTO)) }
    val theme: kotlinx.coroutines.flow.StateFlow<ThemeMode> get() = _theme
    fun setTheme(mode: ThemeMode) { put("theme", mode.name); _theme.value = mode }

    /** The platforms (RomM's slugs) the home screen's Random widget picks from; none means all of them. */
    var randomPlatforms: Set<String>
        get() = prefs.getStringSet("randomPlatforms", null)?.toSet().orEmpty()
        set(v) { prefs.edit().putStringSet("randomPlatforms", v).apply(); _randomFrom.value = v }

    private val _randomFrom by lazy { kotlinx.coroutines.flow.MutableStateFlow(randomPlatforms) }
    /** [randomPlatforms], for screens to follow. */
    val randomFrom: kotlinx.coroutines.flow.StateFlow<Set<String>> get() = _randomFrom

    private val _ignored by lazy {
        kotlinx.coroutines.flow.MutableStateFlow(Ignored(prefs.getStringSet("ignoredFolders", null)?.toSet().orEmpty(), prefs.getStringSet("ignoredGames", null)?.toSet().orEmpty()))
    }
    /** Folders and games only on the device that are left out of the app's lists, counts and uploads. */
    val ignored: kotlinx.coroutines.flow.StateFlow<Ignored> get() = _ignored

    fun ignoreFolder(folder: String, on: Boolean = true) = setIgnored { it.copy(folders = if (on) it.folders + folder else it.folders - folder) }
    fun ignoreGames(paths: Collection<String>, on: Boolean = true) = setIgnored { it.copy(games = if (on) it.games + paths else it.games - paths.toSet()) }

    @Synchronized
    private fun setIgnored(change: (Ignored) -> Ignored) {
        val now = change(_ignored.value)
        prefs.edit().putStringSet("ignoredFolders", now.folders).putStringSet("ignoredGames", now.games).apply()
        _ignored.value = now
    }

    private val _accepted by lazy { kotlinx.coroutines.flow.MutableStateFlow(prefs.getStringSet("acceptedDifferences", null)?.toSet().orEmpty()) }
    /** The differences between a game here and on RomM not to warn of, by [GameItem.differenceId]. */
    val accepted: kotlinx.coroutines.flow.StateFlow<Set<String>> get() = _accepted

    @Synchronized
    fun acceptDifference(id: String, on: Boolean = true) {
        // One of the same file accepted before is of a version that's gone.
        val now = _accepted.value.filterNot { it.substringBefore('\n') == id.substringBefore('\n') }.toSet() + listOfNotNull(id.takeIf { on })
        prefs.edit().putStringSet("acceptedDifferences", now).apply()
        _accepted.value = now
    }

    /** Updates, DLC and such the user said the game of, by path: that game's file name. */
    val extraOwners: Map<String, String>
        get() = prefs.getStringSet("extraOwners", null).orEmpty().associate { it.substringAfter('\n') to it.substringBefore('\n') }

    /** Sets whose the file at [path] is, or with null forgets it, as it does of files that are gone. */
    @Synchronized
    fun setExtraOwner(path: String, game: String?) {
        val now = extraOwners.filterKeys { it != path && java.io.File(it).let { f -> f.exists() || f.parentFile?.exists() != true } } + listOfNotNull(game?.let { path to it })
        prefs.edit().putStringSet("extraOwners", now.map { (p, g) -> "$g\n$p" }.toSet()).apply()
    }

    /** The games' files on RomM being replaced by one of another name, as [Extras] tells them: until that's over RomM has both. */
    var replacing: Set<String>
        get() = prefs.getStringSet("replacing", null)?.toSet().orEmpty()
        set(v) = prefs.edit().putStringSet("replacing", v).apply()

    /** Whether a file added is then deleted from where it was picked: as the user last chose. */
    var removeAdded: Boolean
        get() = prefs.getBoolean("removeAdded", false)
        set(v) = prefs.edit().putBoolean("removeAdded", v).apply()

    private val _warnOfMove by lazy { kotlinx.coroutines.flow.MutableStateFlow(prefs.getBoolean("warnOfMove", true)) }
    /** Whether to say, before an upload that does it, that RomM moves the game into a folder. Off once that's been acknowledged. */
    val warnOfMove: kotlinx.coroutines.flow.StateFlow<Boolean> get() = _warnOfMove
    fun setWarnOfMove(on: Boolean) { prefs.edit().putBoolean("warnOfMove", on).apply(); _warnOfMove.value = on }

    private val _compressUploads by lazy { kotlinx.coroutines.flow.MutableStateFlow(prefs.getBoolean("compressUploads", false)) }
    /** Whether RomM is asked to compress what's uploaded to it. */
    val compressUploads: kotlinx.coroutines.flow.StateFlow<Boolean> get() = _compressUploads
    fun setCompressUploads(on: Boolean) { prefs.edit().putBoolean("compressUploads", on).apply(); _compressUploads.value = on }

    override var updatesCheckedAt: Long
        get() = prefs.getLong("updatesCheckedAt", 0)
        set(v) { prefs.edit().putLong("updatesCheckedAt", v).apply() }
    override var updateFound: String?
        get() = str("updateFound")
        set(v) = put("updateFound", v)

    private val _lookForUpdates by lazy { kotlinx.coroutines.flow.MutableStateFlow(prefs.getBoolean("lookForUpdates", true)) }
    /** Whether the app asks GitHub by itself if there's a newer version of it. */
    val lookForUpdates: kotlinx.coroutines.flow.StateFlow<Boolean> get() = _lookForUpdates
    fun setLookForUpdates(on: Boolean) { prefs.edit().putBoolean("lookForUpdates", on).apply(); _lookForUpdates.value = on }

    private val _updatePutOff by lazy { kotlinx.coroutines.flow.MutableStateFlow(str("updatePutOff")) }
    /** The version Home doesn't tell of any more, as the user said "Not now". Settings still offers it. */
    val updatePutOff: kotlinx.coroutines.flow.StateFlow<String?> get() = _updatePutOff
    fun putOffUpdate(version: String) { put("updatePutOff", version); _updatePutOff.value = version }

    /** How many backups of each replaced save or state to keep on this device; null keeps them all. */
    var keepBackups: Int?
        get() = prefs.getInt("keepBackups", 10).takeIf { it > 0 }
        set(v) = prefs.edit().putInt("keepBackups", v ?: 0).apply()

    /** Whether the server's games were compared with the device's at least once (the app then compares by itself when it opens). */
    var compared: Boolean
        get() = prefs.getBoolean("compared", false)
        set(v) = prefs.edit().putBoolean("compared", v).apply()

    // ------------------------------------------------------------------ folders

    /** What was last read of each, by its text: screens ask on every redraw. */
    private val parsed = java.util.concurrent.ConcurrentHashMap<String, Pair<String, Any?>>()
    @Suppress("UNCHECKED_CAST")
    private fun <T> parse(key: String, of: kotlinx.serialization.KSerializer<T>): T? {
        val text = str(key) ?: return null
        parsed[key]?.let { (was, value) -> if (was == text) return value as T? }
        return runCatching { json.decodeFromString(of, text) }.getOrNull().also { parsed[key] = text to it }
    }

    private fun paths(key: String): List<String>? = parse(key, listOf)
    private fun setPaths(key: String, v: List<String>) = put(key, json.encodeToString(listOf, v.distinct()))

    /** Library Roots: folders with a folder per platform (`ROMs/gba`, `ROMs/psx`). */
    fun roots(): List<File> = (paths("roots") ?: foundRoots()).map(::File)
    /** Whether the user picked them, so that [roots] needn't look for them. */
    fun rootsSet(): Boolean = paths("roots") != null
    fun setRoots(v: List<String>) = setPaths("roots", v)

    /** Where emulators keep save files (RetroArch's `saves`). */
    fun saveFolders(): List<File> = paths("saveFolders").orEmpty().map(::File)
    fun setSaveFolders(v: List<String>) = setPaths("saveFolders", v)

    private fun map(key: String): Map<String, String> = parse(key, mapOf).orEmpty()
    @Synchronized private fun setIn(key: String, name: String, v: String?) =
        put(key, json.encodeToString(mapOf, if (v == null) map(key) - name else map(key) + (name to v)))
    private fun platformKey(states: Boolean) = if (states) "platformStates" else "platformSaves"

    /**
     * The folder a platform's saves (or, with [states], save states) are in when it isn't the shared one, by
     * [app.rommsync.roms.Platforms.system]: empty for a platform that's off.
     */
    fun platformFolders(states: Boolean): Map<String, String> = map(platformKey(states))
    fun setPlatformFolder(states: Boolean, system: String, v: String?) = setIn(platformKey(states), system, v)
    private fun foldersOfPlatforms(states: Boolean) = platformFolders(states).mapValues { (_, p) -> if (p.isEmpty()) emptyList() else listOf(File(p)) }
    fun platformSaves(): Map<String, List<File>> = foldersOfPlatforms(false)
    fun platformStates(): Map<String, List<File>> = foldersOfPlatforms(true)

    /** The folders the user picked for apps with a save folder per game. Peanuts' was once kept apart. */
    fun appFolders(): AppFolders {
        val old = str("switchSaves")?.let { mapOf(FolderSaves.PEANUTS_NAME to it) }.orEmpty()
        return AppFolders((old + map("appFolders")).filterValues { it.isNotEmpty() })
    }
    fun setAppFolder(app: String, v: String?) {
        if (app == FolderSaves.PEANUTS_NAME) put("switchSaves", null)
        setIn("appFolders", app, v)
    }

    /** Where emulators keep save states (RetroArch's `states`). */
    fun stateFolders(): List<File> = paths("stateFolders").orEmpty().map(::File)
    fun setStateFolders(v: List<String>) = setPaths("stateFolders", v)

    /** Internal storage and every SD card or USB drive mounted now. */
    fun volumes(): List<File> {
        val sm = context.getSystemService(StorageManager::class.java)
        val mounted = runCatching { sm.storageVolumes.filter { it.state == Environment.MEDIA_MOUNTED }.mapNotNull { it.directory } }.getOrDefault(emptyList())
        return (listOf(Environment.getExternalStorageDirectory()) + mounted).distinctBy { it.path }
    }

    /** `ROMs` folders at the top of each volume (any case). */
    private fun foundRoots(): List<String> = volumes().flatMap { v ->
        v.listFiles()?.filter { it.isDirectory && it.name.equals("roms", true) }?.map { it.path }.orEmpty()
    }
}
