package app.rommsync.roms

/**
 * Name handling for likely Matches: DAT names follow No-Intro/Redump conventions
 * ("Legend of Zelda, The - A Link to the Past (USA) (Rev 1)"), file names are whatever people
 * called them ("The Legend of Zelda - A Link to the Past (U) [!].sfc").
 */
object Titles {
    private val marks = Regex("\\p{M}+")
    private val others = Regex("[^\\p{L}\\p{N}]+")
    private val roundTags = Regex("""\(([^)]*)\)""")
    private val tagGroup = Regex("""\(([^)]*)\)|\[([^]]*)]""")

    /** Known ROM and disc extensions, stripped before comparing names. */
    val extensions = setOf(
        "zip", "7z", "chd", "iso", "cue", "bin", "gdi", "cso", "zso", "rvz", "wbfs", "m3u", "pbp",
        "nes", "sfc", "smc", "gb", "gbc", "gba", "nds", "3ds", "n64", "z64", "v64", "md", "gen", "smd", "sms",
        "gg", "pce", "a26", "a78", "lnx", "ngp", "ngc", "ws", "wsc", "vb", "32x", "j64", "img", "sgx", "fds",
        "gcm", "gcz", "wia", "dax", "zar", "cci", "cia", "cxi", "zcci", "zcia", "zcxi", "nsp", "nsz", "xci", "xcz",
    )

    fun stripExtension(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        val base = if (ext in extensions) name.substringBeforeLast('.') else name
        // "Game (USA).dec.iso": a decrypted PS3 image, named so to tell it from the encrypted dump.
        return if (base.endsWith(".dec", ignoreCase = true)) base.dropLast(4) else base
    }

    /** The title alone, for comparing: no tags, no "the", no punctuation, lowercase. */
    fun title(name: String): String =
        // Accents go: No-Intro writes "Pokemon", people (and hacks) often "Pokémon".
        java.text.Normalizer.normalize(stripExtension(name), java.text.Normalizer.Form.NFD).replace(marks, "")
            .replace(tagGroup, " ").lowercase()
            .replace("&", " and ")
            .replace(others, " ")
            .split(' ').filter { it.isNotEmpty() && it != "the" }
            .joinToString(" ")

    /** Tags like "usa", "rev 1", "disc 2" from the (...) groups; [...] dump flags are left out. */
    fun tags(name: String): Set<String> =
        roundTags.findAll(stripExtension(name))
            .flatMap { it.groupValues[1].split(',') }
            .map { it.trim().lowercase() }.filter { it.isNotEmpty() }
            .map { regionAliases[it] ?: it }
            .toSet()

    private val regionAliases = mapOf("u" to "usa", "us" to "usa", "e" to "europe", "eu" to "europe", "j" to "japan", "jp" to "japan", "w" to "world")

    private val regions = setOf("usa", "europe", "japan", "world", "korea", "china", "asia", "australia", "brazil", "france", "germany", "spain", "italy", "canada")

    private fun disc(tags: Set<String>) = tags.firstOrNull { it.startsWith("disc ") }

    /**
     * How well a release's name fits a file's name, given equal titles. Higher is better; a
     * different disc number rules it out (null).
     */
    fun score(file: String, release: String): Int? {
        val ft = tags(file)
        val rt = tags(release)
        if (disc(ft) != disc(rt)) return null
        var s = 10 * (ft intersect rt).size
        // A release from a region the file didn't name is a weaker guess; one with extra
        // non-region tags (Beta, Proto, Rev 1) even more so.
        s -= 2 * (rt - ft).count { it in regions }
        s -= 3 * (rt - ft).count { it !in regions }
        return s
    }

    /** Whether a file with this extension could be one of a release's files ([releaseExts]). */
    fun compatible(fileExt: String, releaseExts: Set<String>): Boolean = when (val e = fileExt.lowercase()) {
        "zip", "7z" -> true
        "chd", "cue", "bin", "iso", "gdi", "cso", "zso", "pbp" -> releaseExts.any { it in setOf("cue", "bin", "iso", "gdi", "img") }
        "rvz", "wbfs", "gcz" -> releaseExts.any { it in setOf("iso", "rvz") }
        "smc" -> "sfc" in releaseExts || "smc" in releaseExts
        "z64", "v64", "n64" -> releaseExts.any { it in setOf("z64", "n64", "v64") }
        "md", "gen", "smd" -> releaseExts.any { it in setOf("md", "gen", "smd", "bin") }
        else -> e in releaseExts
    }
}
