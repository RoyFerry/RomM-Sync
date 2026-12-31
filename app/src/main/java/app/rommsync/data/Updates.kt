package app.rommsync.data

import app.rommsync.jobs.Jobs
import app.rommsync.romm.ByteSteps
import app.rommsync.romm.RommIdentity
import app.rommsync.ui.AppJobs
import app.rommsync.jobs.said
import app.rommsync.ui.active
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.CancellationException

/** A version of this app that's out on GitHub, with the APK to install, and the [profile] Android compiles it by if the release has one. */
@Serializable
data class AppRelease(val version: String, val notes: String, val url: String, val size: Long, val sha256: String, val profile: ReleaseFile? = null)

@Serializable
data class ReleaseFile(val url: String, val size: Long, val sha256: String)

/** What's known of updates. [newer] is the newest release if it's newer than this app; [note] says how the last look ended, if the user asked for it. */
data class UpdateState(val newer: AppRelease? = null, val checking: Boolean = false, val note: String? = null, val failed: Boolean = false)

/** What [Updates] remembers from one start to the next. */
interface UpdateMemory {
    /** When GitHub last answered. */
    var updatesCheckedAt: Long
    /** The newest release found, as JSON. */
    var updateFound: String?
}

/**
 * Updates of this app from its releases on GitHub. [source] is the address that tells the newest one:
 * GitHub leaves drafts and pre-releases out of it, and answers 404 while there's none or the
 * repository is private. Nothing is downloaded until the user says so, and Android asks again before
 * it installs it.
 */
class Updates(
    private val source: String, private val pkg: String, private val version: String, private val jobs: Jobs, private val dir: File, private val memory: UpdateMemory,
    /** Throws, saying why, if the APK isn't this app in the version given, by the same maker. */
    private val check: (File, String) -> Unit,
    private val install: (String, List<Apk>, () -> Boolean) -> Unit,
    private val now: () -> Long = System::currentTimeMillis,
    /** Whether this Android takes the profiles releases have, which are in the form it has had since 12. */
    private val profiles: Boolean = true,
) {
    private val json = Json { ignoreUnknownKeys = true }

    private val _state = MutableStateFlow(UpdateState(
        // Not one that's been installed since.
        memory.updateFound?.let { runCatching { json.decodeFromString<AppRelease>(it) }.getOrNull() }?.takeIf { newer(it.version, version) },
    ))
    val state: StateFlow<UpdateState> get() = _state

    /** Whether it's been a day since GitHub was last asked. */
    fun due(): Boolean = (now() - memory.updatesCheckedAt).let { it < 0 || it > DAY }

    /** Asks GitHub for the newest release. Blocks. One the app does by itself ([quiet]) says nothing if it can't. */
    fun look(quiet: Boolean = false) {
        // Before it waits for one under way, so the user sees theirs was taken.
        if (!quiet) _state.update { it.copy(checking = true, note = null, failed = false) }
        synchronized(this) { if (!quiet || due()) ask(quiet) }
    }

    private fun ask(quiet: Boolean) {
        val result = runCatching { newest() }
        result.onSuccess { r ->
            val found = r?.takeIf { newer(it.version, version) }
            memory.updateFound = found?.let { json.encodeToString(AppRelease.serializer(), it) }
            _state.update { if (quiet) it.copy(newer = found) else UpdateState(found, note = if (found != null) null else if (r == null) "No releases yet." else "You have the newest version.") }
        }.onFailure { e ->
            if (!quiet) _state.update { it.copy(checking = false, note = "Couldn't check for updates: ${e.said()}", failed = true) }
        }
    }

    private fun newest(): AppRelease? {
        val c = open(source)
        try {
            val status = c.responseCode
            memory.updatesCheckedAt = now()
            when (status) {
                200 -> {}
                404 -> return null
                403, 429 -> throw IOException("GitHub is limiting requests. Try again in an hour.")
                else -> throw IOException("GitHub answered with error $status")
            }
            val text = c.inputStream.use { i -> i.readNBytesUpTo(MAX_ANSWER) }.decodeToString()
            val r = runCatching { json.decodeFromString<GitHubRelease>(text) }.getOrElse { throw IOException("GitHub's answer couldn't be read") }
            if (r.draft || r.prerelease) return null
            val v = versionOf(r.tag) ?: throw IOException("release ${r.tag} has no readable version")
            val apk = r.assets.singleOrNull { it.name.endsWith(".apk", ignoreCase = true) && it.state == "uploaded" } ?: throw IOException("release $v doesn't have one APK to install")
            // Only a stand-in for GitHub, to test with, is without https.
            if (!apk.url.startsWith("https://") && source.startsWith("https://")) throw IOException("the download of $v isn't over https")
            val sha = apk.sha256 ?: throw IOException("GitHub gives no checksum for release $v")
            // The app does without, only slower at first.
            val profile = r.assets.singleOrNull { it.name.endsWith(".dm", ignoreCase = true) && it.state == "uploaded" && it.size in 1..MAX_PROFILE && (it.url.startsWith("https://") || !source.startsWith("https://")) }
            return AppRelease(v, r.body.orEmpty().trim(), apk.url, apk.size, sha, profile?.sha256?.let { ReleaseFile(profile.url, profile.size, it) })
        } finally {
            c.disconnect()
        }
    }

    /**
     * Downloads [r], then installs it once all other work queued by then is done: Android closes the
     * app for that, which would cut the work short.
     */
    fun update(r: AppRelease) {
        if (updating()) return
        val name = subject(r.version)
        jobs.run(AppJobs.GET_UPDATE, quiet = true, subject = name) {
            val apk = File(dir, "${r.version}.apk")
            val profile = File(dir, "${r.version}.dm")
            try {
                dir.deleteRecursively()
                dir.mkdirs()
                val bytes = ByteSteps(this, "Downloading $name")
                download(ReleaseFile(r.url, r.size, r.sha256), apk, ::isCancelled) { progress(it, r.size); bytes.at(it, r.size) }
                check(apk, r.version)
                // Not worth failing the update over.
                if (profiles) r.profile?.let { p -> try { download(p, profile, ::isCancelled) {} } catch (_: IOException) { profile.delete() } }
            } catch (e: Exception) {
                apk.delete()
                profile.delete()
                // The release may have been changed since it was looked at.
                memory.updatesCheckedAt = 0
                throw e
            }
            jobs.run(AppJobs.UPDATE, subject = name, alone = true, onSkip = { apk.delete(); profile.delete() }) {
                step("Confirm the update. The app will close.")
                try {
                    install(pkg, listOf(Apk(apk.name, apk.length(), profile.takeIf { it.isFile }) { apk.inputStream() }), ::isCancelled)
                } finally {
                    apk.delete()
                    profile.delete()
                }
                null
            }
            null
        }
    }

    fun updating(): Boolean = jobs.list.value.any { it.active() && (it.label == AppJobs.GET_UPDATE || it.label == AppJobs.UPDATE) }

    private fun download(r: ReleaseFile, to: File, isCancelled: () -> Boolean, onBytes: (Long) -> Unit) {
        val sha = MessageDigest.getInstance("SHA-256")
        val c = open(r.url)
        try {
            if (c.responseCode != 200) throw IOException("GitHub answered with error ${c.responseCode}")
            var got = 0L
            c.inputStream.use { i ->
                to.outputStream().use { o ->
                    val buf = ByteArray(1 shl 16)
                    while (true) {
                        if (isCancelled()) throw CancellationException("Cancelled")
                        val n = i.read(buf)
                        if (n < 0) break
                        got += n
                        if (got > r.size) break
                        o.write(buf, 0, n)
                        sha.update(buf, 0, n)
                        onBytes(got)
                    }
                }
            }
            if (got != r.size) throw IOException("the download is the wrong size. Try again.")
            if (sha.digest().joinToString("") { "%02x".format(it) } != r.sha256) throw IOException("the download was damaged. Try again.")
        } finally {
            c.disconnect()
        }
    }

    private fun open(url: String) = (URI(url).toURL().openConnection() as HttpURLConnection).apply {
        connectTimeout = 10_000
        readTimeout = 30_000
        // GitHub wants one. Java's own would name the device.
        setRequestProperty("User-Agent", "RomM-Sync/${RommIdentity.version}")
        setRequestProperty("Accept", if (url == source) "application/vnd.github+json" else "application/octet-stream")
    }

    private fun java.io.InputStream.readNBytesUpTo(max: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(1 shl 14)
        while (true) {
            val n = read(buf)
            if (n < 0) return out.toByteArray()
            out.write(buf, 0, n)
            if (out.size() > max) throw IOException("GitHub's answer is too long")
        }
    }

    @Serializable
    private class GitHubRelease(
        @SerialName("tag_name") val tag: String, val body: String? = null, val draft: Boolean = false, val prerelease: Boolean = false, val assets: List<Asset> = emptyList(),
    )

    @Serializable
    private class Asset(val name: String, val size: Long, val state: String = "uploaded", val digest: String? = null, @SerialName("browser_download_url") val url: String) {
        val sha256: String? get() = digest?.lowercase()?.takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:")
    }

    companion object {
        private const val DAY = 24 * 60 * 60_000L
        private const val MAX_ANSWER = 2 shl 20
        private const val MAX_PROFILE = 4L shl 20
        private val VERSION = Regex("v?(\\d{1,6}(\\.\\d{1,6}){0,3})")

        /** What the Job that installs [version] is about; once the app runs as that version, it's done (see [installed]). */
        fun subject(version: String) = "RomM Sync $version"

        /** Whether [j], cut short as the app was closed, was the update to [version], which is what runs now. */
        fun installed(j: app.rommsync.jobs.JobInfo, version: String) = j.label == AppJobs.UPDATE && j.subject == subject(version)

        /** The version a release's tag names ("v0.7.0"), or null. */
        fun versionOf(tag: String): String? = VERSION.matchEntire(tag.trim())?.groupValues?.get(1)

        /** Whether version [a] is newer than [b], number by number: 0.10 is newer than 0.9. */
        fun newer(a: String, b: String): Boolean {
            fun parts(v: String) = v.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
            val (x, y) = parts(a) to parts(b)
            for (i in 0 until maxOf(x.size, y.size)) (x.getOrElse(i) { 0 } compareTo y.getOrElse(i) { 0 }).let { if (it != 0) return it > 0 }
            return false
        }
    }
}
