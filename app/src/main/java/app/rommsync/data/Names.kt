package app.rommsync.data

import app.rommsync.roms.Titles

private val TAGS = Regex("\\s*(\\([^()]*\\)|\\[[^\\[\\]]*])")

/** What to search metadata for, for the file or folder [fsName]: its name without its extension and its tags ("(USA)", "[b]"). */
fun searchName(fsName: String): String {
    val base = Titles.stripExtension(fsName)
    return base.replace(TAGS, "").replace('_', ' ').trim().ifEmpty { base }
}

private fun extension(name: String) = name.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }

/** The name, without its extension, RomM's web UI gives [base] once patched with [patch]. */
fun patchedName(base: String, patch: String): String = "${base.removeSuffix(extension(base))} (patched-${patch.removeSuffix(extension(patch))})"

/** [typed] as the name of a patched [base]: RomM keeps the kind of file, so it has the same extension. */
fun patchedFile(typed: String, base: String): String = extension(base).let { ext -> typed.trim().let { if (ext.isNotEmpty() && it.endsWith(ext, true)) it.dropLast(ext.length) else it } + ext }
