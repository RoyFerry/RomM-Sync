package app.rommsync.data

import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/** One game's data folder, as root reaches it. Only these can be read or changed as root. */
@android.annotation.SuppressLint("SdCardPath") // Other apps' folders, which Android has no name for.
class GameFolder private constructor(val path: String, val part: DataPart) {
    companion object {
        /** Android's user this app runs as, each of whom has folders of their own. */
        private val user = userOf(android.os.Process.myUid())
        internal fun userOf(uid: Int) = uid / 100_000

        fun shared(pkg: String) = GameFolder("/data/media/$user/Android/data/${checked(pkg)}", DataPart.SHARED)
        fun private(pkg: String) = GameFolder("/data/user/$user/${checked(pkg)}", DataPart.PRIVATE)
        /** For tests, on folders of their own. */
        internal fun at(dir: File, part: DataPart) = GameFolder(dir.canonicalPath.also { require(it.count { c -> c == '/' } >= 2) }, part)

        /** A package name has no quotes, slashes or dots by themselves, so the folder can't be any but a game's. */
        private fun checked(pkg: String) = pkg.also { require(AndroidNames.validPackage(it)) { "Not a package name" } }
    }
}

/** Reads and replaces games' data folders as root, on devices that have it. */
class RootShell(private val runner: RootRunner) {
    /** Whether root is given. A root app asks the user. Blocks. */
    fun granted(): Boolean = runner.granted()

    private fun <T> run(script: String, input: (OutputStream) -> Unit = {}, output: (InputStream) -> T): T = runner.run(script, input, output)

    fun stop(pkg: String) {
        require(AndroidNames.validPackage(pkg))
        run("am force-stop $pkg") { it.readBytes() }
    }

    fun exists(dir: GameFolder): Boolean = run("if [ -d ${quoted(dir.path)} ]; then echo yes; fi") { it.readBytes().decodeToString().trim() } == "yes"

    /** Gives every file in [dir], but for what its part leaves out. */
    fun read(dir: GameFolder, each: (DataFile) -> Unit) {
        if (runner.spools) {
            // Each on a line of its own: all of it, then what's left out of it.
            val left = (dir.part.kept + dir.part.nested).joinToString("\n") { val f = quoted("${dir.path}/$it"); "if [ -d $f ] && [ ! -L $f ] && [ ! -L ${quoted("${dir.path}/${it.substringBefore('/')}")} ]; then du -sk $f; fi" }
            val sizes = run("du -sk ${quoted(dir.path)}\n$left") { it.readBytes().decodeToString() }.trim().lines().map { it.split('\t', ' ')[0].toLongOrNull() ?: 0 }
            room((sizes.first() - sizes.drop(1).sum()).coerceAtLeast(0) shl 10)
        }
        return unpack(dir, each)
    }

    /** Throws unless there's room for [bytes] more, and some to spare: a full device is in trouble. */
    private fun room(bytes: Long) {
        val free = File("/data").usableSpace
        if (free in 1 until bytes + (256L shl 20)) throw IOException("not enough space: ${bytes shr 20} MB needed, ${free shr 20} MB free")
    }

    private fun unpack(dir: GameFolder, each: (DataFile) -> Unit) = run(readScript(dir)) { out ->
        val tar = TarArchiveInputStream(out.buffered(1 shl 18))
        while (true) {
            val e = tar.nextEntry ?: break
            // No links, sockets and such.
            if (e.isFile && !e.isSymbolicLink && !e.isLink) each(DataFile(e.name.removePrefix("./"), e.lastModifiedDate.time, tar))
        }
        // The padding at the end: tar would fail if nobody took it.
        val rest = ByteArray(8192)
        while (out.read(rest) >= 0) Unit
    }

    /**
     * Makes [dir] hold [files] of [z], but for what its part leaves alone. They're put in a folder
     * inside it first, as the game's own; only once all are there does the old data make way.
     */
    fun replace(z: ZipFile, files: List<Pair<String, ZipEntry>>, dir: GameFolder, isCancelled: () -> Boolean) {
        room(SaveBundle.size(files.map { it.second }) * if (runner.spools) 2 else 1)
        run(replaceScript(dir), { to -> tar(z, files, to, isCancelled) }) { it.readBytes() }
    }

    companion object {
        /** What the names of the app's own folders in a game's begin with. */
        const val TEMP = ".rommsync-"
        /** The last file sent: without it, the rest never came. */
        private const val WHOLE = "${TEMP}whole"

        /** The device's root: that of its maker if it has that and it answers, which needs no root app, else su. Blocks. [dir] is a private folder to work in. */
        fun here(dir: File) = RootShell(PServer(dir).takeIf { PServer.present() && (!hasSu() || it.granted()) } ?: Su())

        /** Whether the device seems to have root. This only looks for it: asking is up to the user. */
        fun present(): Boolean = PServer.present() || hasSu()

        private fun hasSu(): Boolean = (System.getenv("PATH").orEmpty().split(':') + listOf("/system/bin", "/system/xbin", "/sbin", "/su/bin", "/product/bin", "/debug_ramdisk"))
            .any { it.isNotEmpty() && File(it, "su").exists() }

        internal fun quoted(s: String) = "'" + s.replace("'", "'\\''") + "'"

        /** The command that deletes one of the app's own folders inside [dir]: its full path is written out, never left to a variable. */
        private fun remove(dir: GameFolder, own: String): String {
            require(own.startsWith(TEMP) && '/' !in own)
            return listOf("rm", "-r", "-f", "--", quoted("${dir.path}/$own")).joinToString(" ")
        }

        /** Every name in a folder, but . and .. themselves. */
        private const val ALL = "* .[!.]* ..?*"
        /** True for whatever is at [f], a path quoted for the shell: a link to nothing too. */
        private fun there(f: String) = "{ [ -e $f ] || [ -L $f ]; }"

        /** Puts the names in the folder the script is in into its arguments, without those left alone and the app's own. */
        private fun names(part: DataPart) =
            "set --; for f in $ALL; do case \"\$f\" in ${part.kept.joinToString("|")}|$TEMP*) continue;; esac; if ${there("\"\$f\"")}; then set -- \"\$@\" \"./\$f\"; fi; done"

        /**
         * Defines `back`, which returns the old data from where it was set aside, and calls it if a restore
         * was cut off half way (by a crash or an empty battery): what's set aside then is the only copy.
         *
         * A restore moves the old data to "old", makes "swap" once all of it is there, moves the new in,
         * and is done when "old" is renamed to "done". So with "swap", all that's in the folder is new or
         * made since; without it, some may be old data that wasn't moved yet, and stays.
         */
        private fun recover(dir: GameFolder): String {
            val at = quoted(dir.path)
            val (old, swap, done) = listOf("old", "swap", "done").map { quoted("${dir.path}/$TEMP$it") }
            return listOf(
                "back() {",
                "if [ -d $swap ]; then ${names(dir.part)}; if [ \$# -gt 0 ]; then mv \"\$@\" $swap/ || return 1; fi; mv $swap $done || return 1; fi",
                "[ -d $done ] || mkdir -m 700 $done || return 1",
                "for f in $old/* $old/.[!.]* $old/..?*; do if ${there("\"\$f\"")}; then n=\"\${f##*/}\"; if ${there("$at/\"\$n\"")}; then mv $at/\"\$n\" $done/ || return 1; fi; mv \"\$f\" $at/ || return 1; fi; done",
                "}",
                "tidy() { ${listOf("new", "old", "swap", "done").joinToString("; ") { remove(dir, "$TEMP$it") }}; }",
                "if [ -d $old ]; then ${remove(dir, "${TEMP}done")}; back; fi", "tidy",
            ).joinToString("\n")
        }

        internal fun readScript(dir: GameFolder) =
            listOf("set -e", "cd ${quoted(dir.path)}", recover(dir), names(dir.part), "if [ \$# -gt 0 ]; then exec tar -c -f - ${dir.part.nested.joinToString("") { "--exclude=${quoted("./$it")} " }}\"\$@\"; fi").joinToString("\n")

        internal fun replaceScript(dir: GameFolder): String {
            val at = quoted(dir.path)
            val (new, old, swap, done) = listOf("new", "old", "swap", "done").map { quoted("${dir.path}/$TEMP$it") }
            return listOf(
                // The archive says what each file may be; root's own idea of that would take rights away.
                "set -e", "umask 0", "cd $at", recover(dir),
                // Whose the folder is, and its SELinux label: the new files get the same.
                "owner=\$(stat -c %u:%g .)", "label=\$(ls -dZ . | tr ' ' '\\n' | grep -m 1 ':.*:' || true)",
                "mkdir -m 700 $new",
                "if ! { tar -x -f - -C $new && [ -e $new/$WHOLE ] && chown -R \"\$owner\" $new && { [ -z \"\$label\" ] || chcon -R \"\$label\" $new; }; }; then tidy; exit 1; fi",
                "mkdir -m 700 $old",
                "fill() { for f in $new/* $new/.[!.]* $new/..?*; do if [ \"\${f##*/}\" != $WHOLE ] && ${there("\"\$f\"")}; then mv \"\$f\" $at/ || return 1; fi; done; }",
                names(dir.part),
                "if ! { { [ \$# -eq 0 ] || mv \"\$@\" $old/; } && mkdir -m 700 $swap && fill && mv $old $done; }; then back; tidy; exit 1; fi",
                // Caches deeper in went aside with the folder they're in. Only now that the restore is done, so that it can't be undone without them; they aren't worth failing it.
                *dir.part.nested.map { n ->
                    val (top, name) = n.split('/', limit = 2).map(::quoted)
                    "keep() { [ -d $done/$top/$name ] && [ ! -L $done/$top ] && [ ! -L $at/$top ] || return 0; " +
                        "if [ ! -e $at/$top ]; then mkdir -m 2771 $at/$top && chown \"\$owner\" $at/$top && { [ -z \"\$label\" ] || chcon \"\$label\" $at/$top; } || return 0; fi; " +
                        "[ -e $at/$top/$name ] || mv $done/$top/$name $at/$top/; }; keep || true"
                }.toTypedArray(),
                "tidy",
            ).joinToString("\n")
        }

        private fun tar(z: ZipFile, files: List<Pair<String, ZipEntry>>, to: OutputStream, isCancelled: () -> Boolean) {
            val count = SaveBundle.limit()
            val buffer = to.buffered(1 shl 18)
            val t = TarArchiveOutputStream(buffer, "UTF-8")
            t.setLongFileMode(TarArchiveOutputStream.LONGFILE_GNU)
            t.setBigNumberMode(TarArchiveOutputStream.BIGNUMBER_STAR)
            val dirs = HashSet<String>()
            for ((path, e) in files) {
                if (e.size < 0) throw IOException("the save has a file of unknown size")
                val parents = generateSequence(path.substringBeforeLast('/', "")) { it.substringBeforeLast('/', "") }.takeWhile { it.isNotEmpty() }.toList().asReversed()
                for (d in parents) if (dirs.add(d)) { t.putArchiveEntry(TarArchiveEntry("$d/").apply { mode = DIR }); t.closeArchiveEntry() }
                // If there's more or less of it than it says, the archive refuses it.
                t.putArchiveEntry(TarArchiveEntry(path).apply { size = e.size; mode = FILE; if (e.time > 0) setModTime(e.time) })
                z.getInputStream(e).use { copy(it, t, isCancelled, count) }
                t.closeArchiveEntry()
            }
            t.putArchiveEntry(TarArchiveEntry(WHOLE).apply { size = 0; mode = FILE })
            t.closeArchiveEntry()
            // Only now: one cut short by an error mustn't look whole.
            t.finish()
            // Its own flush stops short of the buffer.
            buffer.flush()
        }

        private const val DIR = 0x41F9 // drwxrwx--x
        private const val FILE = 0x81B0 // -rw-rw----
    }
}
