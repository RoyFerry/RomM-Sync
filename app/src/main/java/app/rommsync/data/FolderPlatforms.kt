package app.rommsync.data

import app.rommsync.romm.AppFolders
import app.rommsync.romm.FolderApp
import app.rommsync.romm.FolderSaves
import app.rommsync.romm.RommPlatforms
import app.rommsync.roms.Platforms

/** A platform on the page with where its saves (or save states) are. */
data class FolderPlatform(
    val key: String,
    val name: String,
    /** What its own folder is kept under: [Platforms.system]. */
    val system: String,
    /** How many saves RomM has for it. */
    val onRomm: Int,
    /** Whether its saves are files named after the games, rather than a folder per game. */
    val files: Boolean,
    /** The emulators that keep a save folder per game, installed or with a folder set. */
    val apps: List<FolderApp>,
)

/** Which platforms and emulators have folders to set. */
object FolderPlatforms {
    private val RETROARCH = listOf("com.retroarch", "com.retroarch.aarch64", "com.retroarch.ra32")

    /** Platforms no RetroArch core on Android plays. */
    private val NOT_RETROARCH = setOf(
        "android", "androidapps", "androidgames", "desktop", "emulators", "epic", "kodi", "lutris", "pc", "ps2", "ps3", "ps4", "psvita",
        "steam", "switch", "switch2", "wiiu", "windows", "windows3x", "windows9x", "win", "xbox", "xbox360", "xboxone",
    )

    /** The packages to look for on the device. */
    val packages: Set<String> = (RETROARCH + FolderSaves.apps.flatMap { it.packages }).toSet()

    /** The system [p] is. A folder of the user's own naming says less of what's played there than RomM's slug. */
    private fun known(p: PlatformItem): String =
        p.slug?.let { Platforms.system(RommPlatforms.folderOf(it)) }?.takeIf { Platforms.byFolder(it) != null } ?: Platforms.system(p.folder ?: p.slug.orEmpty())

    /** What [p] is called in [FolderApp.platform], if its emulators keep a save folder per game. */
    private fun appPlatform(p: PlatformItem): String? = FolderSaves.platformOf(p.slug?.takeIf { FolderSaves.formatOf(it.lowercase()) != null } ?: known(p))

    /**
     * The names of the platforms of [library] whose saves (or, with [states], save states) are synced: those with games both here and on RomM and a
     * folder of their [own] (empty for one that's off) or picked for their [apps], and those in the [shared] folders
     * with a game among [roms], the ones synced so far. Any platform could have saves in those.
     */
    fun synced(library: Library, roms: Set<Int>, own: Map<String, String>, shared: Boolean, apps: AppFolders, states: Boolean): List<String> =
        library.platforms.filter { it.slug != AndroidBackups.ANDROID }.filter { p ->
            val saved = library.gamesOf(p.key).any { it.romId in roms }
            val chosen = own[Platforms.system(p.folder ?: known(p))]
            val platform = if (states) null else appPlatform(p)
            when {
                platform != null -> (saved || p.both > 0) && apps.of(FolderSaves.appsOf(platform)).isNotEmpty()
                chosen != null -> (saved || p.both > 0) && chosen.isNotEmpty()
                else -> saved && shared
            }
        }.map { it.name }.distinct().sortedBy { it.lowercase() }

    /**
     * The platforms of [library] to show: those RomM has saves for ([saved], how many by ROM id), those an
     * emulator among the [installed] packages plays, those whose folder was set before
     * ([own]), and those of apps with a folder [set]: one since uninstalled can still hold the others up.
     */
    fun of(library: Library, saved: Map<Int, Int>, installed: Set<String>, own: Set<String>, states: Boolean, set: Set<String> = emptySet()): List<FolderPlatform> {
        val counts = HashMap<String, Int>()
        for ((rom, n) in saved) library.game("r$rom")?.let { counts.merge(it.platformKey, n, Int::plus) }
        val retroArch = RETROARCH.any { it in installed }
        return library.platforms.filter { it.slug != AndroidBackups.ANDROID }.mapNotNull { p ->
            val known = known(p)
            val system = Platforms.system(p.folder ?: known)
            val format = if (states) null else FolderSaves.formatOf(p.slug?.lowercase() ?: known) ?: FolderSaves.formatOf(known)
            val apps = FolderSaves.apps.filter { a -> a.format == format && (a.name in set || a.packages.any { it in installed }) && a.platform == appPlatform(p) }
            val onRomm = counts[p.key] ?: 0
            val plays = retroArch && known !in NOT_RETROARCH
            val shown = onRomm > 0 || apps.isNotEmpty() || (plays && p.onDevice > 0) || system in own
            if (!shown) null else FolderPlatform(p.key, p.name, system, onRomm, format == null, apps)
        }.sortedBy { it.name.lowercase() }
    }
}
