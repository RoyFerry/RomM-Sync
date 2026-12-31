package app.rommsync.data

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Environment
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit

/** An APK to install. With its [profile], Android compiles it as it's installed, not some night it's charging. */
class Apk(val name: String, val size: Long, val profile: File? = null, val open: () -> InputStream)

/** What backing up Android games needs of the device (tests have their own). */
interface AndroidDevice {
    /** The apps the user installed, that can be opened. */
    fun apps(): List<InstalledApp>
    fun app(pkg: String): InstalledApp?
    /** Its folder in Android/data, if there's one the app may use. */
    fun shared(pkg: String): File?
    /** Where its expansion files go, there or not, if the app may use that. */
    fun obb(pkg: String): File?
    /** Installs [apks] as [pkg], once the user agrees to it. Blocks until it's done. */
    fun install(pkg: String, apks: List<Apk>, isCancelled: () -> Boolean)
}

class ThisDevice(private val context: Context) : AndroidDevice {
    private val pm get() = context.packageManager

    /** Android's question whether to install an app, for the activity to show once it's in front. */
    val question = MutableStateFlow<Intent?>(null)
    @Volatile private var unasked = false

    /** The question couldn't be shown, so nobody will answer it. */
    fun couldNotAsk() { unasked = true }

    override fun apps(): List<InstalledApp> =
        pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0).map { it.activityInfo.applicationInfo }
            .distinctBy { it.packageName }.filter { it.flags and ApplicationInfo.FLAG_SYSTEM == 0 && it.packageName != context.packageName }
            .mapNotNull { a -> runCatching { of(a) }.getOrNull() }.sortedBy { it.label.lowercase() }

    override fun app(pkg: String): InstalledApp? = try { of(pm.getApplicationInfo(pkg, 0)) } catch (_: PackageManager.NameNotFoundException) { null }

    @Suppress("DEPRECATION") // Games from before categories say it with the flag.
    private fun of(a: ApplicationInfo): InstalledApp {
        val p = pm.getPackageInfo(a.packageName, 0)
        return InstalledApp(
            a.packageName, pm.getApplicationLabel(a).toString(), p.versionName.orEmpty(), p.longVersionCode,
            listOf(File(a.sourceDir)) + a.splitSourceDirs.orEmpty().map(::File),
            isGame = a.category == ApplicationInfo.CATEGORY_GAME || a.flags and ApplicationInfo.FLAG_IS_GAME != 0,
        )
    }

    private fun android(folder: String) = File(Environment.getExternalStorageDirectory(), "Android/$folder")
    private fun others(folder: String) = android(folder).list().orEmpty().any { it != context.packageName && it != ".nomedia" }

    /** Whether this device lets the app into other apps' folders in Android/data, which Android itself doesn't since 11. */
    fun reachesShared(): Boolean = others("data")

    /** The same of Android/obb, which it does for apps that may install others. */
    fun reachesObb(): Boolean = pm.canRequestPackageInstalls() || others("obb")

    override fun shared(pkg: String): File? = File(android("data"), pkg).takeIf { it.isDirectory && it.list() != null && it.canWrite() }
    override fun obb(pkg: String): File? = File(android("obb"), pkg).takeIf { reachesObb() }

    /**
     * Throws unless [apk] is this app in [version], newer than the one running and signed by the same
     * maker. Android checks the last two as well, but would tell the user to uninstall the app first.
     */
    @Suppress("DEPRECATION") // Before Android 14 a file's signers may only be read when they're asked for the old way too.
    fun checkUpdate(apk: File, version: String) {
        val signers = PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES
        val got = pm.getPackageArchiveInfo(apk.path, signers) ?: throw IOException("the download isn't a valid app")
        val own = pm.getPackageInfo(context.packageName, signers)
        if (got.packageName != own.packageName) throw IOException("the download is another app, ${got.packageName}")
        // Those it was signed with before are named too, if its key was ever replaced.
        val theirs = got.signingInfo?.run { if (hasMultipleSigners()) apkContentsSigners else signingCertificateHistory }.orEmpty().toList() + got.signatures.orEmpty().toList()
        if (own.signingInfo?.apkContentsSigners.orEmpty().none { it in theirs }) throw IOException("not installed: its signing key doesn't match")
        if (got.versionName != version || got.longVersionCode <= own.longVersionCode) throw IOException("the download isn't the expected version, or isn't newer")
    }

    override fun install(pkg: String, apks: List<Apk>, isCancelled: () -> Boolean) {
        val installer = pm.packageInstaller
        val id = installer.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            // Another app under this one's name is refused.
            setAppPackageName(pkg)
            setSize(apks.sumOf { it.size + (it.profile?.length() ?: 0) })
        })
        val action = "${context.packageName}.INSTALLED.$id"
        val results = ArrayBlockingQueue<Pair<Int, String?>>(8)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                val status = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
                if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) question.value = IntentCompat.getParcelableExtra(i, Intent.EXTRA_INTENT, Intent::class.java)
                else results.offer(status to i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE))
            }
        }
        var over = false
        var answer: PendingIntent? = null
        unasked = false
        try {
            ContextCompat.registerReceiver(context, receiver, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
            installer.openSession(id).use { s ->
                // Android knows whose a profile is by the name.
                for ((n, a) in apks.withIndex()) a.profile?.let { p -> s.openWrite("$n.dm", 0, p.length()).use { out -> p.inputStream().use { it.copyTo(out) }; s.fsync(out) } }
                for ((n, a) in apks.withIndex()) s.openWrite("$n.apk", 0, a.size).use { out -> a.open().use { copy(it, out, isCancelled, SaveBundle.limit("the file on RomM is damaged", a.size)) }; s.fsync(out) }
                // Android fills in how it went, so it can't be immutable; it only goes to this app.
                answer = PendingIntent.getBroadcast(context, id, Intent(action).setPackage(context.packageName), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
                s.commit(answer!!.intentSender)
            }
            val until = System.currentTimeMillis() + 10 * 60_000
            while (true) {
                val (status, message) = results.poll(500, TimeUnit.MILLISECONDS) ?: run {
                    if (isCancelled()) throw CancellationException("Cancelled")
                    if (unasked) throw IOException("couldn't show Android's install prompt")
                    if (System.currentTimeMillis() > until) throw IOException("the install prompt wasn't answered")
                    null
                } ?: continue
                over = true
                when (status) {
                    PackageInstaller.STATUS_SUCCESS -> return
                    PackageInstaller.STATUS_FAILURE_ABORTED -> throw CancellationException("Not installed")
                    PackageInstaller.STATUS_FAILURE_STORAGE -> throw IOException("there's not enough space to install it")
                    PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> throw IOException("it doesn't run on this device")
                    PackageInstaller.STATUS_FAILURE_CONFLICT -> throw IOException("the installed one is newer or signed differently. Uninstall it first; that deletes its data")
                    else -> throw IOException("Android didn't install it" + (message?.let { ": $it" } ?: ""))
                }
            }
        } finally {
            question.value = null
            runCatching { context.unregisterReceiver(receiver) }
            answer?.cancel()
            if (!over) runCatching { installer.abandonSession(id) }
        }
    }
}
