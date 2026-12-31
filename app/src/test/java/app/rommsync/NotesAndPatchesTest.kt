package app.rommsync

import androidx.compose.ui.text.font.FontWeight
import app.rommsync.data.patchedFile
import app.rommsync.data.patchedName
import app.rommsync.data.searchName
import app.rommsync.ui.markdown
import org.junit.Assert.assertEquals
import org.junit.Test

class NotesAndPatchesTest {
    @Test fun notesShowTheirMarkdown() {
        assertEquals("Codes\n•  up up\n☑ done\n☐ to do", markdown("# Codes\n- up up\n- [x] done\n- [ ] to do").text)
        val s = markdown("a **bold** word, *slanted*, `x*y*z` and save_file_1")
        assertEquals("a bold word, slanted, x*y*z and save_file_1", s.text)
        assertEquals("bold", s.spanStyles.single { it.item.fontWeight == FontWeight.Bold }.let { s.text.substring(it.start, it.end) })
        assertEquals("in *code*\nafter 2 * 3 * 4", markdown("```\nin *code*\n```\nafter 2 * 3 * 4").text)
    }

    @Test fun aSearchLeavesOutTheTags() {
        assertEquals("Zelda - The Minish Cap", searchName("Zelda - The Minish Cap (USA) (Rev 1) [b].gba"))
        assertEquals("(Unl)", searchName("(Unl).zip"))
    }

    @Test fun aPatchedGameKeepsItsExtension() {
        assertEquals("Game (USA) (patched-Hack v1.2)", patchedName("Game (USA).gba", "Hack v1.2.bps"))
        assertEquals("My hack v1.2.gba", patchedFile(" My hack v1.2 ", "Game (USA).gba"))
        assertEquals("My hack.gba", patchedFile("My hack.GBA", "Game (USA).gba"))
    }
}
