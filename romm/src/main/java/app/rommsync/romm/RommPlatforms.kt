package app.rommsync.romm

import app.rommsync.roms.Platforms

/**
 * Which Library platform folder (ES-DE's names) a RomM platform is. RomM names platforms by
 * IGDB slug ("genesis-slash-megadrive", "dc") and keeps their folders under its own fs_slug,
 * which is often an ES-DE name already. The user can change any mapping.
 */
object RommPlatforms {
    /** RomM slugs whose ES-DE folder isn't the slug itself. */
    private val folders = mapOf(
        "genesis-slash-megadrive" to "genesis", "megadrive" to "genesis", "genesis" to "genesis",
        "dc" to "dreamcast", "ngc" to "gc", "gamecube" to "gc", "3ds" to "n3ds", "new-nintendo-3ds" to "n3ds",
        "sms" to "mastersystem", "sega32" to "sega32x", "sega-32x" to "sega32x", "sg1000" to "sg-1000",
        "turbografx16--1" to "tg16", "turbografx-16-slash-pc-engine" to "tg16", "pc-engine" to "tg16",
        "turbografx-16-slash-pc-engine-cd" to "tg-cd", "pc-engine-cd" to "tg-cd", "pc-fx" to "pcfx",
        "lynx" to "atarilynx", "jaguar" to "atarijaguar", "pokemon-mini" to "pokemini",
        "neo-geo-pocket" to "ngp", "neo-geo-pocket-color" to "ngpc", "neo-geo-cd" to "neogeocd",
        "wonderswan-color" to "wonderswancolor", "philips-cd-i" to "cdimono1", "cd-i" to "cdimono1",
        "3do-interactive-multiplayer" to "3do", "virtual-boy" to "virtualboy", "famicom-disk-system" to "fds",
        "playstation" to "psx", "ps" to "psx", "ps-vita" to "psvita", "vita" to "psvita",
        "neogeoaes" to "neogeo", "neogeomvs" to "neogeo", "neo-geo" to "neogeo",
        "atari-2600" to "atari2600", "atari-5200" to "atari5200", "atari-7800" to "atari7800",
    )

    /** The ES-DE folder name of the platform RomM calls [slug], as far as it's known; else [slug]. */
    fun folderOf(slug: String): String = slug.lowercase().let { folders[it] ?: it }

    /** Whether [n] is safe as one file or folder name here (no path, nothing hidden). */
    fun validName(n: String): Boolean =
        n.isNotEmpty() && n.length <= 255 && n != "." && n != ".." && !n.startsWith(".") && n.none { it == '/' || it == '\\' || it.code < 0x20 }

    /** Platform folders a name is safe as (one plain folder name). */
    fun validFolder(f: String): Boolean =
        f.isNotEmpty() && f.length <= 64 && f != "." && f != ".." && !f.startsWith(".") && f.all { it.isLetterOrDigit() || it in "-_ .+" }

    /** Whether [s] works as a RomM platform folder (fs_slug): plain letters, digits, - and _. */
    fun validSlug(s: String): Boolean =
        s.isNotEmpty() && s.length <= 64 && s.all { (it.isLetterOrDigit() && it.code < 128) || it == '-' || it == '_' }

    /**
     * The folder for [p]: the user's choice, else a known ES-DE folder for its slug or fs_slug,
     * else a folder of that name the Library already has. Null when nothing fits.
     */
    fun folderFor(p: RommPlatform, overrides: Map<String, String>, existing: Set<String>): String? {
        overrides[p.slug]?.let { return it.ifEmpty { null } }
        return guess(p, existing)
    }

    fun guess(p: RommPlatform, existing: Set<String>): String? {
        val candidates = listOf(p.fsSlug, p.slug).map { it.lowercase() }
        val lowerExisting = existing.associateBy { it.lowercase() }
        // What each slug names: the table first ("megadrive" is an ES-DE folder too, but RomM's Mega
        // Drive has always gone to genesis/), then a platform folder of that name.
        val named = candidates.flatMap { c -> listOfNotNull(folders[c], Platforms.byFolder(c)?.folder) }
        // A folder the Library has, as it's spelled there (fs_slug "pcengine" for a Library with tg16/
        // still pairs by its slug; Switch/ stays Switch/), else the first a slug names.
        named.firstNotNullOfOrNull { lowerExisting[it] }?.let { return it }
        for (c in candidates) lowerExisting[c]?.let { return it }
        named.firstOrNull()?.let { return it }
        val label = norm(p.label)
        return Platforms.all.firstOrNull { norm(it.name) == label }?.folder
    }

    private fun norm(s: String) = s.lowercase().replace(Regex("[^a-z0-9]"), "")
}
