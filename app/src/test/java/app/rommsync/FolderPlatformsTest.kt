package app.rommsync

import app.rommsync.data.FolderPlatforms
import app.rommsync.romm.AppFolders
import app.rommsync.data.GameItem
import app.rommsync.data.Library
import app.rommsync.data.PlatformItem
import app.rommsync.data.Where
import org.junit.Assert.assertEquals
import org.junit.Test

/** Which platforms and emulators the pages with save folders list. */
class FolderPlatformsTest {
    private fun platform(id: Int, slug: String, folder: String?, here: Int) = PlatformItem("p$id", id, slug, slug, folder, here, 0, 1)
    private fun game(rom: Int, platform: Int) = GameItem("r$rom", "Game $rom", "p$platform", "", Where.ROMM, rom, null, false, 0, "g", null)
    private val library = Library(
        1,
        listOf(
            platform(1, "gba", "gba", 2), platform(2, "switch", "switch", 1), platform(3, "switch-2", "switch2", 0), platform(4, "ngc", "gc", 0),
            platform(5, "genesis-slash-megadrive", "megadrive", 0), platform(6, "android", "android", 3), platform(7, "ps3", "ps3", 0),
        ),
        listOf(game(10, 1), game(40, 4), game(70, 7), game(60, 6)),
    )
    private fun of(saved: Map<Int, Int>, installed: Set<String>, own: Set<String> = emptySet(), states: Boolean = false) =
        FolderPlatforms.of(library, saved, installed, own, states).map { p -> "${p.name}:${p.onRomm}:${p.files}:${p.apps.joinToString("+") { it.name }}" }

    @Test fun listsPlatformsWithSavesOnRommOrAnEmulatorHere() {
        assertEquals(
            listOf("gba:0:true:", "ngc:2:true:", "ps3:1:false:", "switch:0:false:Peanuts+Eden"),
            of(mapOf(40 to 2, 70 to 1, 60 to 5), setOf("com.retroarch.aarch64", "dev.nxnative.android.peanuts", "dev.eden.eden_emulator.nightly")),
        )
        assertEquals(
            "one uninstalled can still be reset", listOf("switch:0:false:Eden"),
            FolderPlatforms.of(library, emptyMap(), emptySet(), emptySet(), false, set = setOf("Eden")).map { p -> "${p.name}:${p.onRomm}:${p.files}:${p.apps.joinToString("+") { it.name }}" },
        )
        assertEquals(listOf("switch-2:0:false:Bananative"), of(emptyMap(), setOf("dev.bananative.android")))
    }

    private fun synced(roms: Set<Int>, own: Map<String, String> = emptyMap(), shared: Boolean = true, apps: Map<String, String> = emptyMap(), states: Boolean = false) =
        FolderPlatforms.synced(library, roms, own, shared, AppFolders(apps), states)

    @Test fun platformsWithAFolderAndGamesHereAreSynced() {
        assertEquals("nothing set", emptyList<String>(), synced(emptySet(), shared = false))
        assertEquals("in the shared folder, only those with a save synced", listOf("gba"), synced(setOf(10)))
        assertEquals("no longer, without it", emptyList<String>(), synced(setOf(10), shared = false))
        assertEquals("off", emptyList<String>(), synced(setOf(10), own = mapOf("gba" to "")))
        assertEquals("its own folder, nothing synced yet", listOf("gba"), synced(emptySet(), own = mapOf("gba" to "/saves"), shared = false))
        assertEquals("a folder for a platform with no games here", emptyList<String>(), synced(emptySet(), own = mapOf("genesis" to "/saves")))
        val unpaired = Library(1, listOf(PlatformItem("fswitch", null, null, "switch", "switch", 0, 3, 0)), emptyList())
        assertEquals("games RomM doesn't have", emptyList<String>(), FolderPlatforms.synced(unpaired, emptySet(), emptyMap(), true, AppFolders(mapOf("Eden" to "/eden")), false))
        assertEquals("any of its emulators' folder", listOf("switch"), synced(emptySet(), apps = mapOf("Eden" to "/eden")))
        assertEquals("the shared folder isn't for one with a folder per game", emptyList<String>(), synced(setOf(70)))
        assertEquals(listOf("gba", "ps3"), synced(setOf(70, 10), apps = mapOf("ARMSX3" to "/ps3")))
        assertEquals("states are in files, for any platform", listOf("switch"), synced(emptySet(), own = mapOf("switch" to "/states"), apps = mapOf("ARMSX3" to "/ps3"), states = true))
    }

    @Test fun withoutRetroArchOnlyWhatRommHasOrWasSetIsListed() {
        assertEquals(listOf("gba:1:true:"), of(mapOf(10 to 1), emptySet()))
        assertEquals(listOf("genesis-slash-megadrive:0:true:"), of(emptyMap(), emptySet(), own = setOf("genesis")))
        assertEquals("states are RetroArch's alone", listOf("gba:0:true:"), of(emptyMap(), setOf("com.retroarch", "dev.nxnative.android.peanuts"), states = true))
    }
}
