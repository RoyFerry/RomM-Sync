package app.rommsync.romm

/**
 * The formats RomM's "Convert library" task stores games in, and which files it can bring to each, as
 * RomM 5.5's backend/adapters/services/rom_converto.py has them. RomM's API says which formats a
 * platform can have, but not which files it converts to them.
 */
object RomFormats {
    private class Op(val target: String, platforms: String, exts: String, val out: String) {
        val platforms = platforms.split(' ').toSet()
        val exts = exts.split(' ')
    }

    private const val DVD = "psp ps2"
    private const val SWITCH = "switch switch-2"
    private val OPS = listOf(
        Op("z3ds", "3ds", ".cia", ".zcia"), Op("z3ds", "3ds", ".cci .3ds", ".zcci"), Op("z3ds", "3ds", ".cxi", ".zcxi"),
        Op("cso", DVD, ".iso .chd", ".cso"), Op("zso", DVD, ".iso .chd", ".zso"),
        Op("chd", "$DVD psx saturn segacd dc", ".cue .iso", ".chd"), Op("chd", DVD, ".cso .zso .dax", ".chd"),
        Op("rvz", "ngc", ".iso .gcm .gcz .nkit.iso .nkit.gcz", ".rvz"),
        Op("rvz", "wii", ".iso .wbfs .wia .gcz .nkit.iso .nkit.gcz", ".rvz"),
        Op("nsz", SWITCH, ".nsp", ".nsz"), Op("xcz", SWITCH, ".xci", ".xcz"),
        Op("zar", "xbox360", ".iso", ".zar"),
    )

    /** The formats that make files smaller, the most widely opened first. The rest (`iso`, `nsp`...) store them as they are. */
    val COMPRESSED: List<String> = listOf("chd", "rvz", "nsz", "xcz", "z3ds", "zar", "cso", "zso")

    /** Extensions of files that are compressed already. */
    private val PACKED = listOf(".chd", ".rvz", ".nsz", ".xcz", ".zcia", ".zcci", ".zcxi", ".zar", ".cso", ".zso", ".dax", ".gcz", ".wia")

    /** What the file [name] of platform [slug] would be called once RomM has compressed it to [target], or null if RomM can't or it's in that format. */
    fun converted(slug: String, target: String, name: String): String? {
        if (target !in COMPRESSED) return null
        val n = name.lowercase()
        // The longer extension, so that .nkit.iso isn't taken for .iso.
        val (op, ext) = OPS.filter { it.target == target && slug in it.platforms }.flatMap { op -> op.exts.filter(n::endsWith).map { op to it } }.maxByOrNull { it.second.length } ?: return null
        return name.dropLast(ext.length) + op.out
    }

    fun isCompressed(name: String): Boolean = name.lowercase().let { n -> PACKED.any(n::endsWith) }

    /** Families of extensions the same dump goes by, whatever its format. */
    private val FAMILIES = listOf(
        listOf(".nkit.iso", ".nkit.gcz", ".iso", ".gcm", ".cue", ".chd", ".cso", ".zso", ".dax", ".rvz", ".wbfs", ".wia", ".gcz", ".zar"),
        listOf(".3ds", ".cci", ".zcci", ".cia", ".zcia"),
        listOf(".cxi", ".zcxi"),
        listOf(".nsp", ".nsz"),
        listOf(".xci", ".xcz"),
    )

    /** What [name] has in common with the same dump in another format: its name without the extension, and which family that is of. Null for other files. */
    fun stem(name: String): String? {
        val n = name.lowercase()
        FAMILIES.forEachIndexed { i, exts -> exts.firstOrNull(n::endsWith)?.let { return "$i/" + n.dropLast(it.length) } }
        return null
    }
}

/** How RomM is set up to convert the games it keeps. */
data class RommConversion(
    /** Whether the server has it turned on, which only its own settings (`ROM_CONVERTO_ENABLED`) can. */
    val enabled: Boolean,
    /** Whether RomM can save a change to [formats]. */
    val writable: Boolean,
    /** The format RomM keeps each platform's games in, by the platform's slug; those without one are left as they are. */
    val formats: Map<String, String>,
    /** The formats each platform can have. */
    val targets: Map<String, List<String>>,
)

/** How RomM's work on a task stands. [total] is -1 while unknown. */
data class RommTask(val id: String, val status: String, val processed: Int = 0, val total: Int = -1) {
    val ended: Boolean get() = status in setOf("finished", "failed", "stopped", "canceled")
    val finished: Boolean get() = status == "finished"
}
