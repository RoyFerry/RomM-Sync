package app.rommsync.romm

import io.ktor.http.ContentType
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.respondText
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.routing
import io.ktor.utils.io.toByteArray
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.atomic.AtomicBoolean

class RommClientTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun anUploadRommIsSlowToJoinIsNotCancelled() {
        val cancelled = AtomicBoolean(false)
        val server = embeddedServer(CIO, port = 0) {
            routing {
                post("/api/roms/upload/start") { call.respondText("""{"upload_id": "u1"}""", ContentType.Application.Json) }
                put("/api/roms/upload/{id}") { call.receiveChannel().toByteArray(); call.respondText("{}", ContentType.Application.Json) }
                // Still joining the chunks when the client stops waiting.
                post("/api/roms/upload/{id}/complete") { delay(3_000); call.respondText("{}", ContentType.Application.Json) }
                post("/api/roms/upload/{id}/cancel") { cancelled.set(true); call.respondText("{}", ContentType.Application.Json) }
            }
        }.start(false)
        try {
            val port = runBlocking { server.engine.resolvedConnectors().first().port }
            val rom = tmp.newFile("Game.iso").apply { writeText("a big game") }
            assertFalse("the caller looks for it later", RommClient("http://127.0.0.1:$port", "tok", readTimeoutMs = 500).upload(1, rom, rom.name))
            assertFalse(cancelled.get())
        } finally { server.stop(0, 0) }
    }

    /** RomM takes a chunk, or the last word, and never answers. */
    private fun stalls(onChunk: Boolean, onStart: Boolean = false, upload: (RommClient, java.io.File, () -> Boolean) -> Unit) {
        val reached = java.util.concurrent.CountDownLatch(1)
        val cancelled = AtomicBoolean(false)
        val server = embeddedServer(CIO, port = 0) {
            routing {
                post("/api/roms/upload/start") { if (onStart) { reached.countDown(); delay(60_000) }; call.respondText("""{"upload_id": "u1"}""", ContentType.Application.Json) }
                put("/api/roms/upload/{id}") { call.receiveChannel().toByteArray(); if (onChunk) { reached.countDown(); delay(60_000) }; call.respondText("{}", ContentType.Application.Json) }
                post("/api/roms/upload/{id}/complete") { reached.countDown(); delay(60_000) }
                post("/api/roms/upload/{id}/cancel") { cancelled.set(true); call.respondText("{}", ContentType.Application.Json) }
            }
        }.start(false)
        try {
            val port = runBlocking { server.engine.resolvedConnectors().first().port }
            val rom = tmp.newFile().apply { writeText("a big game") }
            val stop = AtomicBoolean(false)
            kotlin.concurrent.thread(isDaemon = true) { reached.await(); stop.set(true) }
            val from = System.nanoTime()
            upload(RommClient("http://127.0.0.1:$port", "tok"), rom, stop::get)
            assertTrue("it's hung up on, not waited for", System.nanoTime() - from < 10_000_000_000)
            assertEquals("RomM is told only of one it isn't joining yet", onChunk, cancelled.get())
        } finally { server.stop(0, 0) }
    }

    @Test fun aStalledUploadIsHungUpOnWhenCancelled() = stalls(onChunk = true) { api, rom, stop ->
        org.junit.Assert.assertThrows(java.util.concurrent.CancellationException::class.java) { api.upload(1, rom, "Game.iso", isCancelled = stop) }
    }

    @Test fun oneRommDoesntEvenStartIsHungUpOn() = stalls(onChunk = false, onStart = true) { api, rom, stop ->
        org.junit.Assert.assertThrows(java.util.concurrent.CancellationException::class.java) { api.upload(1, rom, "Game.iso", isCancelled = stop) }
    }

    @Test fun anUploadCancelledWhileRommJoinsItIsStillRomms() = stalls(onChunk = false) { api, rom, stop ->
        assertFalse(api.upload(1, rom, "Game.iso", isCancelled = stop))
    }

    @Test fun picturesComeOnlyFromRommsOwnFolder() {
        val url = "http://127.0.0.1:1"
        val api = RommClient(url, "tok")
        assertEquals("$url/assets/romm/resources/roms/1/c.png?ts=2026-09-22%2015%3A42%3A52", api.resourceUrl("roms/1/c.png?ts=2026-09-22 15:42:52"))
        assertEquals("$url/assets/romm/resources/roms/1/Game%20%5BUSA%5D%2525.png", api.resourceUrl("roms/1/Game [USA]%25.png"))
        assertEquals("$url/assets/romm/resources/roms/1/c.png", api.resourceUrl("/assets/romm/resources/roms/1/c.png"))
        for (bad in listOf("roms/1/x.png#frag", "../../etc/passwd", "https://elsewhere/x.png", "")) assertNull(bad, api.resourceUrl(bad))
    }
}
