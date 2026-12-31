package app.rommsync.data

import android.annotation.SuppressLint
import android.os.IBinder
import android.os.Parcel
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.TimeUnit

/** A way to run a shell script as root. */
interface RootRunner {
    /** Runs [script] on what [input] writes, and gives what it writes to [output]. Throws if it fails. Blocks. */
    fun <T> run(script: String, input: (OutputStream) -> Unit, output: (InputStream) -> T): T

    /** Whether what goes in and out takes up space on the way. */
    val spools: Boolean

    /** Whether it gives root. May ask the user. Blocks. */
    fun granted(): Boolean
}

private const val FAILED = "root couldn't reach the game's data"

/** Root from a root app, through su. [argv] makes the command that runs a script. */
class Su(private val argv: (String) -> List<String> = { listOf("su", "-c", it) }) : RootRunner {
    override val spools = false

    override fun granted(): Boolean = runCatching {
        val p = start("id -u")
        p.outputStream.close()
        if (!p.waitFor(60, TimeUnit.SECONDS)) { p.destroy(); return false }
        p.inputStream.use { it.readBytes() }.decodeToString().trim() == "0"
    }.getOrDefault(false)

    private fun start(script: String): Process = ProcessBuilder(argv(script)).redirectError(File("/dev/null")).start()

    override fun <T> run(script: String, input: (OutputStream) -> Unit, output: (InputStream) -> T): T {
        val p = try { start(script) } catch (e: IOException) { throw IOException("root can't be used", e) }
        try {
            val wrote = runCatching { p.outputStream.use(input) }
            // Cancelled, or a bad save: that's the reason, whatever the script makes of it.
            wrote.exceptionOrNull()?.let { if (it !is IOException || !it.message.orEmpty().contains("pipe", true)) { p.outputStream.runCatching { close() }; p.waitFor(30, TimeUnit.SECONDS); throw it } }
            val r = p.inputStream.use(output)
            if (p.waitFor() != 0) throw IOException(FAILED)
            return r
        } finally { p.destroy() }
    }
}

/**
 * Root from pserver, the service Retroid and AYN put on their handhelds for apps that set clock speeds
 * and such. It runs a command as root and answers with what that prints.
 *
 * It takes short commands only (it cuts off a long one, or crashes) and no input, so the script, its input and its
 * output are files in [dir], which has to be private to the app: whoever writes there is root.
 */
class PServer(private val dir: File, private val call: (String) -> String? = ::transact) : RootRunner {
    override val spools = true

    override fun granted(): Boolean = runCatching { call("id -u")?.trim() == "0" }.getOrDefault(false)

    override fun <T> run(script: String, input: (OutputStream) -> Unit, output: (InputStream) -> T): T {
        dir.deleteRecursively()
        if (!dir.mkdirs()) throw IOException("couldn't create a temporary folder")
        try {
            val (sh, from, to) = listOf("sh", "in", "out").map { File(dir, it) }
            sh.writeText(script)
            // All of it is there before anything runs: cancelled, or a bad save, and nothing has.
            from.outputStream().use(input)
            // Made here, so what root writes into it is still the app's to read.
            to.createNewFile()
            val command = "cd ${RootShell.quoted(dir.path)} && sh sh <in >out 2>/dev/null; echo $?"
            check(command.length <= MAX_COMMAND) { "Too long for pserver" }
            if (call(command)?.trim() != "0") throw IOException(FAILED)
            from.delete()
            return to.inputStream().use(output)
        } finally { dir.deleteRecursively() }
    }

    companion object {
        /** Past 279 a Retroid Pocket Nova's cuts the rest off without a word; 3000 crashed it. */
        private const val MAX_COMMAND = 270

        // Android has no public way to a service of the device's maker.
        @SuppressLint("PrivateApi")
        private fun service(): IBinder? = runCatching {
            Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java).invoke(null, "PServerBinder") as? IBinder
        }.getOrNull()

        /** Whether the device has it, and lets this app at it. */
        fun present() = service() != null

        private fun transact(command: String): String? {
            val service = service() ?: return null
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            try {
                // The command, and whether to wait for it.
                data.writeStringArray(arrayOf(command, "1"))
                return if (service.transact(0, data, reply, 0)) reply.createByteArray()?.decodeToString() else null
            } catch (e: android.os.RemoteException) { throw IOException("the device's root service stopped", e)
            } finally { data.recycle(); reply.recycle() }
        }
    }
}
