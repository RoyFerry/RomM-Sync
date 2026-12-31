package app.rommsync.roms

import java.io.File

/**
 * What in a platform folder is a game: ROM files by extension (or any archive), and folders
 * other than those holding media, saves, BIOS or updates. Shared by the Library scan and the
 * RomM comparison, so both see a platform folder the same way.
 */
object RomFiles {
    /** Folders inside a platform folder that hold media, saves, BIOS or updates rather than games. */
    val SKIP_DIRS = setOf(
        "media", "images", "videos", "manuals", "downloaded_media", "screenshots", "covers", "saves", "states",
        // Emulator BIOS and firmware often sit in a platform folder; they aren't games.
        "bios", "firmware", "system",
        // Switch emulators' updates, DLC and mods kept beside the games, and xemu's hard disk and MCPX ROM.
        "updates", "update", "dlc", "mods", "recomps", "recomp", "patches", "cheats", "hdd", "mcpx",
        "save-backups",
        // Xendroid+'s folder for Xbox 360 title updates.
        "tu",
    )

    private val romExts = Titles.extensions - setOf("m3u") +
        setOf("img", "ccd", "sub", "mds", "mdf", "cdi", "nsp", "xci", "nsz", "xcz", "nup", "wad", "cia", "rpx", "wua", "wud", "wux", "vpk", "xex", "pkg", "dol", "elf")

    /** Folders inside a platform folder that hold media, saves or BIOS files rather than games. */
    fun isMediaFolder(name: String) = name.lowercase() in SKIP_DIRS

    /** A folder inside a platform folder that only holds games ("ROMs", "Games"), as some people sort them. */
    fun isContainer(name: String) = name.lowercase() in setOf("roms", "games")

    fun isRom(f: File) = !f.name.startsWith(".") && (f.extension.lowercase() in romExts || ArchiveIndex.isArchive(f))
}
