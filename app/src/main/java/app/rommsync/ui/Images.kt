package app.rommsync.ui

import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.drawBehind
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.animation.core.tween
import androidx.compose.animation.Crossfade
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.rommsync.romm.RommClient
import app.rommsync.romm.RommException
import app.rommsync.romm.RommScreenshot
import app.rommsync.data.App
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/**
 * Covers and platform icons from RomM: decoded ones kept in memory, downloaded ones on disk in
 * the app's cache, so scrolling back and opening the app again show them at once.
 */
object Pictures {
    /** Whether the device has 4 GB or less, which an emulator wants more than the app does. Not all of those say they're low on memory. */
    private val lowRam by lazy {
        val am = App.context.getSystemService(android.app.ActivityManager::class.java)
        am.isLowRamDevice || android.app.ActivityManager.MemoryInfo().also(am::getMemoryInfo).totalMem <= 4L shl 30
    }
    private val memory by lazy {
        object : LruCache<String, ImageBitmap>((if (lowRam) 24 else 48) * 1024 * 1024) {
            override fun sizeOf(key: String, value: ImageBitmap) = value.asAndroidBitmap().allocationByteCount.coerceAtLeast(1)
        }
    }
    /** RomM serves pictures fine a few at a time; dozens at once from a scrolled grid just queue up. */
    private val downloads = Semaphore(4)
    /** Pictures RomM doesn't have, and those that couldn't be fetched just now (tried again after [RETRY_MS]), by when to try again. */
    private val missing = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private const val RETRY_MS = 20_000L
    private const val SHOTS = "shots"
    /** How often they were forgotten: what was on its way then isn't kept. */
    private val forgotten = java.util.concurrent.atomic.AtomicInteger()

    private val root get() = File(App.context.cacheDir, "pictures")
    private fun dir(kind: String) = File(root, kind).apply { mkdirs() }

    /** Forgets all of them, on signing out: another RomM has other pictures at the same paths. */
    fun forget() {
        forgotten.incrementAndGet()
        memory.evictAll()
        missing.clear()
        val old = File(root.path + "-old-" + System.nanoTime())
        // Out of the way at once, deleted when there's time.
        if (root.renameTo(old)) Thread { old.deleteRecursively() }.start()
    }

    /** Lets go of the decoded ones when the app is out of view, if the device is short of memory: saves are watched while a game runs. They're still on disk. */
    fun hidden(level: Int) { if (lowRam || level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) memory.evictAll() }

    /** Keeps the disk cache within [max] bytes, and screenshots, which are far bigger than the rest, within [shots] of their own, the longest unused going first. Blocks. */
    fun trim(max: Long = 300L shl 20, shots: Long = 100L shl 20) {
        App.context.cacheDir.listFiles { f -> f.name.startsWith("pictures-old-") }?.forEach { it.deleteRecursively() }
        val files = root.walkTopDown().filter { it.isFile }.map { Triple(it, it.length(), it.lastModified()) }.sortedByDescending { it.third }.toList()
        val (big, rest) = files.partition { it.first.parentFile?.name == SHOTS }
        listOf(big to shots, rest to max).forEach { (some, room) ->
            var kept = 0L
            for ((f, size, _) in some) { kept += size; if (kept > room) f.delete() }
        }
    }
    private fun name(key: String) = MessageDigest.getInstance("SHA-1").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }

    fun peek(key: String): ImageBitmap? = memory.get(key)

    private fun decode(key: String, bytes: ByteArray, px: Int): ImageBitmap? = bitmap(bytes, px, exact = lowRam)?.asImageBitmap()?.also { memory.put(key, it) }

    /**
     * [bytes] decoded, its longer side at least [px] if it's that big, or with [exact] no more than that. Straight into the
     * GPU's memory where Android can, rather than there and here both, unless it's to be [read] or is small: each there takes
     * a file handle or two, and hundreds of badges would use them up.
     */
    private fun bitmap(bytes: ByteArray, px: Int, exact: Boolean, read: Boolean = false): Bitmap? = runCatching {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(java.nio.ByteBuffer.wrap(bytes))) { d, info, _ ->
            val (w, h) = info.size.width to info.size.height
            val long = maxOf(w, h)
            // One cut a little short still shows.
            d.setOnPartialImageListener { true }
            if (read || px <= 256) d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            if (exact) { if (long > px) d.setTargetSize((w * px / long).coerceAtLeast(1), (h * px / long).coerceAtLeast(1)) }
            else {
                var sample = 1
                while (long / (sample * 2) >= px) sample *= 2
                d.setTargetSampleSize(sample)
            }
        }
    }.getOrNull()

    /** A picture from the disk cache, else from [fetch] (then kept on disk). Null if there's none. */
    private suspend fun load(
        kind: String, key: String, px: Int,
        /** What it's called on disk, where it's kept as RomM has it whatever size it's shown at. */
        kept: String = key, decode: (String, ByteArray, Int) -> ImageBitmap? = ::decode, fetch: (RommClient) -> ByteArray?,
    ): ImageBitmap? = withContext(Dispatchers.IO) {
        memory.get(key)?.let { return@withContext it }
        missing[key]?.let { until -> if (System.currentTimeMillis() < until) return@withContext null }
        val f = File(dir(kind), name(kept))
        if (f.isFile) runCatching { decode(key, f.readBytes(), px) }.getOrNull()?.let {
            // Noted as used, for [trim]; a day's precision will do.
            val now = System.currentTimeMillis()
            if (now - f.lastModified() > 24 * 3600_000L) f.setLastModified(now)
            return@withContext it
        }
        val since = forgotten.get()
        val got = downloads.withPermit { runCatching { fetch(App.remote.client()) } }
        if (forgotten.get() != since) return@withContext null
        val bytes = got.getOrNull()
        if (bytes == null) {
            // Only RomM saying there's none is final; being out of reach for a moment isn't.
            val none = got.isSuccess || (got.exceptionOrNull() as? RommException)?.status == 404
            missing[key] = if (none) Long.MAX_VALUE else System.currentTimeMillis() + RETRY_MS
            return@withContext null
        }
        // Whole or not at all: the same one may be on its way twice.
        runCatching {
            val part = File.createTempFile("part", null, f.parentFile)
            try { part.writeBytes(bytes); part.renameTo(f) } finally { part.delete() }
        }
        decode(key, bytes, px)
    }

    suspend fun cover(path: String, px: Int = 480): ImageBitmap? = load("covers", "cover|$px|$path", px, "cover|$CARD_PX|$path") { api -> coverBytes(api, path) }

    /** The cover as the backdrop shows it: blurred, once and very small, as it's then stretched over the screen. That takes no layers of the screen's size, and works before Android 12 too. */
    suspend fun backdrop(path: String): ImageBitmap? = load("covers", backdropKey(path), 96, "cover|$CARD_PX|$path", { key, bytes, px ->
        bitmap(bytes, px, exact = true, read = true)?.let { b ->
            val (w, h) = b.width to b.height
            val pixels = IntArray(w * h)
            b.getPixels(pixels, 0, w, 0, 0, w, h)
            Bitmap.createBitmap(blurred(pixels, w, h, (maxOf(w, h) / 20).coerceAtLeast(1)), w, h, Bitmap.Config.ARGB_8888).asImageBitmap().also { memory.put(key, it) }
        }
    }) { api -> coverBytes(api, path) }

    fun backdropKey(path: String) = "backdrop|$path"

    private fun coverBytes(api: RommClient, path: String) = api.resourceUrl(path)?.let { api.image(it).second }

    /** Where RomM's metadata sources keep their covers. RomM says which address to load, and loading one tells it this device's. */
    private val SOURCES = listOf("igdb.com", "mobygames.com", "screenscraper.fr", "steamgriddb.com", "launchbox-app.com", "unstable.life", "steamstatic.com", "demozoo.org", "libretro.com")

    internal fun fromSource(url: String): Boolean {
        val u = runCatching { java.net.URI(url) }.getOrNull() ?: return false
        val host = u.host?.lowercase() ?: return false
        return u.scheme.equals("https", true) && u.userInfo == null && u.port in setOf(-1, 443) && SOURCES.any { host == it || host.endsWith(".$it") }
    }

    /**
     * The cover of a match not made yet, from the metadata source itself (RomM has only its address), over
     * https and without RomM's sign-in.
     */
    suspend fun sourceCover(url: String, px: Int = 480): ImageBitmap? = load("matches", "cover|$px|$url", px) { fetchPublic(url) }

    private fun fetchPublic(url: String): ByteArray? {
        if (!fromSource(url)) return null
        val c = java.net.URI(url).toURL().openConnection() as java.net.HttpURLConnection
        c.connectTimeout = 10_000
        c.readTimeout = 20_000
        // It could lead anywhere.
        c.instanceFollowRedirects = false
        try {
            if (c.responseCode == 404) return null
            if (c.responseCode !in 200..299) throw java.io.IOException("HTTP ${c.responseCode}")
            if (c.contentType?.substringBefore(';')?.trim()?.lowercase() !in RommClient.IMAGE_TYPES) return null
            val max = 16 shl 20
            // Not readNBytes, which Android has only from 13.
            val out = java.io.ByteArrayOutputStream()
            c.inputStream.use { from ->
                val buf = ByteArray(64 shl 10)
                while (true) {
                    val n = from.read(buf)
                    if (n < 0) break
                    if (out.size() + n > max) return null
                    out.write(buf, 0, n)
                }
            }
            return out.toByteArray()
        } finally { c.disconnect() }
    }

    /** An achievement's picture, from RomM's own copy. */
    suspend fun badge(path: String): ImageBitmap? = load("badges", badgeKey(path), 128) { api -> api.resourceUrl(path)?.let { api.image(it).second } }

    fun badgeKey(path: String) = "badge|$path"

    /** A screenshot, its longer side at least [px]. */
    suspend fun screenshot(s: RommScreenshot, px: Int): ImageBitmap? = load(SHOTS, screenshotKey(s, px), px, "shot|${s.id}|${s.updatedAt}") { api -> api.screenshot(s.id) }

    fun screenshotKey(s: RommScreenshot, px: Int) = "shot|$px|${s.id}|${s.updatedAt}"

    /** The logo of a metadata source, from RomM's web UI. */
    suspend fun sourceLogo(source: String): ImageBitmap? = load("sources", "source|$source", 64) { api -> api.resourceUrl(app.rommsync.romm.MetadataSources.logo(source))?.let { api.image(it).second } }

    suspend fun platformIcon(slug: String): ImageBitmap? = load("platforms", "platform|$slug", 256) { api -> api.platformIcon(slug) }
}

/** The shape of a card, as width over height: that of RomM's own, which covers get picked for. */
internal const val UPRIGHT = 2f / 3f

/**
 * The shape a platform's cards have: [UPRIGHT], unless nearly all of its covers are square or wide, as from a
 * source with scans of the boxes. A cover of another shape is shown whole in it ([Cover]).
 */
object CoverShapes {
    private val prefs by lazy {
        // What versions that went by the shapes of platforms' boxes had learned.
        App.context.deleteSharedPreferences("cover-shapes")
        App.context.getSharedPreferences("learned-cover-shapes", android.content.Context.MODE_PRIVATE)
    }
    private val learned = LearnedShapes(read = { k -> if (prefs.contains(k)) prefs.getFloat(k, 0f) else null }, keep = { k, v -> prefs.edit().putFloat(k, v).apply() })

    fun of(platformKey: String): Float = learned.of(platformKey)

    /** Notes a cover's shape, from the main thread. */
    fun saw(platformKey: String, path: String, width: Int, height: Int) = learned.saw(platformKey, path, width, height)
}

/** Whether a cover of [width] by [height] is so near a card's [shape] that filling the card cuts off next to nothing. */
internal fun fits(width: Int, height: Int, shape: Float): Boolean = (width.toFloat() / height / shape).let { it in 0.88f..1.14f }

/**
 * [CoverShapes], with what an earlier run learned read by [read] and kept by [keep]. A platform's shape stays for
 * all of a run, or cards would change size on the screen as covers load: what's learned is for the next one.
 */
internal class LearnedShapes(private val read: (String) -> Float?, private val keep: (String, Float) -> Unit) {
    private val seen = HashMap<String, HashMap<String, Float>>()
    private val shapes = HashMap<String, Float>()

    fun of(platform: String): Float = shapes.getOrPut(platform) { read(platform) ?: UPRIGHT }

    fun saw(platform: String, path: String, width: Int, height: Int) {
        // Before anything is kept, so that it's this run's.
        of(platform)
        val s = seen.getOrPut(platform) { HashMap() }
        if (width <= 0 || height <= 0 || s.size >= MANY * 4 || path in s) return
        s[path] = width.toFloat() / height
        if (s.size < MANY) return
        val others = s.values.filter { it >= 0.9f }.sorted()
        val shape = if (others.size * 10 >= s.size * 9) others[others.size / 2].let { if (it < 1.18f) 1f else 1.38f } else UPRIGHT
        if (shape != (read(platform) ?: UPRIGHT)) keep(platform, shape)
    }

    private companion object {
        /** How many covers it takes to tell a platform's shape. */
        const val MANY = 12
    }
}

/** How big a card's cover is decoded, at least. */
private const val CARD_PX = 480

/**
 * A game's cover from RomM in [modifier]'s box, or a placeholder with its title. It fills the box, but for one of
 * another shape than its platform's cards: that's shown whole, over a blurred copy of itself.
 */
@Composable
fun Cover(
    path: String?, title: String, modifier: Modifier, px: Int = CARD_PX, platformKey: String? = null,
    load: suspend (String, Int) -> ImageBitmap? = Pictures::cover,
) {
    val key = path?.let { "cover|$px|$it" }
    // A card's smaller one does until the full one has loaded, as when a cover flies to its page.
    fun ready() = key?.let(Pictures::peek) ?: path?.let { Pictures.peek("cover|$CARD_PX|$it") }
    val image by produceState(ready(), key) {
        // The state outlives a change of path: start from what this one has, not from the last one's picture.
        value = ready()
        if (path != null && Pictures.peek(key!!) == null) load(path, px)?.let { value = it }
    }
    // One in memory is there from the start; one that had to be fetched fades in.
    val shown = animateFloatAsState(if (image != null) 1f else 0f, tween(240), label = "cover")
    // Told apart, so a fade is only drawn, not composed again each frame.
    val fading by remember { derivedStateOf { shown.value < 1f } }
    LaunchedEffect(image) { image?.let { if (platformKey != null && path != null) CoverShapes.saw(platformKey, path, it.width, it.height) } }
    val whole = image?.takeIf { platformKey != null && !fits(it.width, it.height, CoverShapes.of(platformKey)) } != null
    val behind by produceState(path?.takeIf { whole }?.let { Pictures.peek(Pictures.backdropKey(it)) }, path, whole) {
        value = if (whole && path != null) Pictures.backdrop(path) else null
    }
    Box(modifier.clip(R.radiusArt).then(if (path == null) Modifier.drawBehind { noCoverArt() } else Modifier.background(Brush.verticalGradient(listOf(R.coverPlaceholderBright, R.coverPlaceholder))))) {
        val img = image
        if (img == null || fading) {
            // One decoded this small is a thumbnail in a list.
            val small = px < CARD_PX
            Text(
                title, color = if (path == null) Color.White else Tone.muted, fontSize = if (small) 10.sp else 13.sp, lineHeight = if (small) 13.sp else 17.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center, maxLines = 4, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.align(Alignment.Center).padding(if (small) 5.dp else 10.dp),
            )
        }
        // Darker, so that the cover stands out from it.
        behind?.takeIf { whole }?.let { Image(it, contentDescription = null, contentScale = ContentScale.Crop, colorFilter = ColorFilter.tint(Color.Black.copy(alpha = 0.3f), BlendMode.SrcAtop), modifier = Modifier.fillMaxSize().graphicsLayer { alpha = shown.value }) }
        if (img != null) Image(img, contentDescription = title, contentScale = if (whole) ContentScale.Fit else ContentScale.Crop, modifier = Modifier.fillMaxSize().graphicsLayer { alpha = shown.value })
    }
}

/** RomM's generated art for a game without a cover: purple, with a darker and a peach blob. */
private fun DrawScope.noCoverArt() {
    if (size.minDimension <= 0f) return
    drawRect(R.artBase)
    val r = size.maxDimension
    drawRect(Brush.radialGradient(listOf(R.artShade, Color.Transparent), Offset(size.width * 0.1f, size.height * 0.15f), r * 0.75f))
    drawRect(Brush.radialGradient(listOf(R.artWarm.copy(alpha = 0.55f), Color.Transparent), Offset(size.width, size.height * 1.05f), r * 0.6f))
    // Keeps the white title readable over the peach.
    drawRect(Color.Black.copy(alpha = 0.22f))
}

/** RomM's icon for platform [slug], or its initials. */
@Composable
fun PlatformIcon(slug: String?, name: String, modifier: Modifier, initials: TextUnit = 18.sp) {
    val image by produceState(slug?.let { Pictures.peek("platform|$it") }, slug) {
        if (slug != null && value == null) value = Pictures.platformIcon(slug)
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        val img = image
        if (img != null) Image(img, contentDescription = name, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
        else Text(
            name.split(' ', '-').filter { it.isNotEmpty() }.take(2).joinToString("") { it.take(1).uppercase() }.ifEmpty { "?" },
            color = R.brand, fontWeight = FontWeight.ExtraBold, fontSize = initials, lineHeight = initials * 1.2f, maxLines = 1,
        )
    }
}

/**
 * RomM's backdrop: the cover of the game in view, blurred and dimmed behind everything, fading
 * over as it changes. Without a cover, a soft glow of the brand's colours.
 */
@Composable
fun BackgroundArt(path: String?) {
    // The last picture stays until the next has loaded, so one fades into the other.
    val image by produceState(path?.let { Pictures.peek(Pictures.backdropKey(it)) }, path) { value = path?.let { Pictures.backdrop(it) } }
    SideEffect { Backdrop.image = image }
    BackdropArt(image)
}

/** The backdrop itself, of the picture that's showing, blurred already ([Pictures.backdrop]). */
@Composable
fun BackdropArt(image: ImageBitmap?) {
    Box(Modifier.fillMaxSize().background(R.bg)) {
        Crossfade(image, animationSpec = tween(700), label = "backdrop") { img ->
            if (img != null) Image(
                img, contentDescription = null, contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(), alpha = 0.4f,
            ) else Box(Modifier.fillMaxSize().drawBehind {
                if (size.minDimension <= 0f) return@drawBehind
                drawRect(Brush.radialGradient(listOf(R.artBase.copy(alpha = 0.42f * R.palette.glow), Color.Transparent), Offset(size.width * 0.85f, 0f), size.maxDimension * 0.6f))
                drawRect(Brush.radialGradient(listOf(R.artWarm.copy(alpha = 0.10f), Color.Transparent), Offset(size.width * 0.1f, size.height * 0.2f), size.maxDimension * 0.45f))
            })
        }
        Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to R.bg.copy(alpha = 0.6f), 0.55f to R.bg.copy(alpha = 0.2f), 1f to R.bg.copy(alpha = 0.45f))))
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to R.bg.copy(alpha = 0.15f), 0.35f to R.bg.copy(alpha = 0.15f), 0.72f to R.bg.copy(alpha = 0.72f), 1f to R.bg.copy(alpha = 0.92f))))
    }
}

/** The opaque picture [pixels], [w] by [h], averaged [by] pixels each way three times over, which comes close to a Gaussian blur. The edges go on as they end. */
internal fun blurred(pixels: IntArray, w: Int, h: Int, by: Int): IntArray {
    var from = pixels
    repeat(3) { from = averaged(averaged(from, w, h, by), h, w, by) }
    return from
}

/** One pass along the rows, turned on its side, so that the next goes along the columns and turns it back. */
private fun averaged(from: IntArray, w: Int, h: Int, by: Int): IntArray {
    val to = IntArray(from.size)
    val n = 2 * by + 1
    for (y in 0 until h) {
        var r = 0; var g = 0; var b = 0
        fun add(x: Int, sign: Int) {
            val c = from[y * w + x.coerceIn(0, w - 1)]
            r += sign * (c shr 16 and 0xFF); g += sign * (c shr 8 and 0xFF); b += sign * (c and 0xFF)
        }
        for (x in -by..by) add(x, 1)
        for (x in 0 until w) {
            to[x * h + y] = (0xFF shl 24) or ((r + by) / n shl 16) or ((g + by) / n shl 8) or ((b + by) / n)
            add(x + by + 1, 1); add(x - by, -1)
        }
    }
    return to
}
