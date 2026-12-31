package app.rommsync

import androidx.compose.ui.geometry.Offset
import app.rommsync.ui.Nav
import app.rommsync.ui.Place
import app.rommsync.ui.Screen
import app.rommsync.ui.Spot
import app.rommsync.ui.Tab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NavTest {
    private val game = Screen.Game("g1")
    private fun inGame() = Nav().apply { show(Tab.PLATFORMS); go(Screen.Platform("gba"), Spot("platforms")); go(game, Spot("games", "g1", 3)) }

    @Test fun aTabComesBackAsItWasLeft() {
        val nav = inGame()
        nav.step(1)
        assertEquals(Screen.Saves, nav.current)
        assertFalse(nav.back())
        nav.step(-1)
        assertEquals(game, nav.current)
        assertTrue(nav.back())
        assertEquals(Spot("games", "g1", 3), nav.returning)
        assertEquals(Screen.Platform("gba"), nav.current)
    }

    @Test fun passingThroughATabKeepsWhereItsFocusWas() {
        val nav = inGame()
        nav.focusAt = Offset(5f, 6f)
        nav.step(1); nav.step(-1); nav.step(1); nav.step(-1)
        assertEquals(Offset(5f, 6f), nav.landing)
    }

    @Test fun openingATabByNameStartsAtItsFirstScreen() {
        val nav = inGame()
        nav.tab(Tab.PLATFORMS)
        assertEquals(listOf(Screen.Platforms), nav.stack)
        assertFalse(nav.back())
    }

    @Test fun aPageOpensAheadAndClosesBack() {
        val nav = inGame()
        assertTrue(nav.ahead)
        nav.back()
        assertFalse(nav.ahead)
        // The same screen twice in a stack: leaving the upper one is still going back.
        nav.go(Screen.Settings, Spot("menu")); nav.go(Screen.Sources, Spot("sources")); nav.go(Screen.Settings, Spot("menu"))
        assertTrue(nav.ahead)
        nav.back()
        assertFalse(nav.ahead)
        nav.jump(Tab.PLATFORMS)
        nav.back()
        assertFalse(nav.ahead)
        assertEquals(Spot("sources"), nav.openedBy)
    }

    @Test fun stepsStopAtTheEndsAndResetClosesEverything() {
        val nav = inGame()
        repeat(9) { nav.step(1) }
        assertEquals(Tab.TRANSFERS, nav.tab)
        repeat(9) { nav.step(-1) }
        assertEquals(Tab.HOME, nav.tab)
        nav.picked[nav.place] = setOf("g1")
        nav.reset()
        assertTrue(nav.picked.isEmpty())
        assertEquals(Tab.HOME, nav.tab)
        assertEquals(Tab.entries.size, nav.open.size)
    }

    @Test fun backReturnsFromATabThatAPageLedTo() {
        val nav = inGame()
        nav.jump(Tab.TRANSFERS)
        nav.jump(Tab.TRANSFERS)
        assertTrue(nav.canGoBack)
        assertTrue(nav.back())
        assertEquals(Tab.PLATFORMS, nav.tab)
        assertEquals(game, nav.current)
        repeat(2) { assertTrue(nav.back()) }
        assertFalse(nav.back())
    }

    @Test fun pickingATabByHandForgetsTheOneLeft() {
        val nav = inGame()
        nav.jump(Tab.TRANSFERS)
        nav.step(-1)
        assertEquals(Tab.SAVES, nav.tab)
        assertFalse(nav.canGoBack)
        nav.jump(Tab.TRANSFERS)
        nav.tab(Tab.TRANSFERS)
        assertFalse(nav.back())
    }

    @Test fun backReopensWhatAJumpToTheSameTabClosed() {
        val nav = inGame()
        nav.jump(Tab.TRANSFERS)
        nav.go(Screen.Settings, Spot("menu"))
        nav.focusAt = Offset(5f, 6f)
        nav.jump(Tab.TRANSFERS)
        nav.jump(Tab.TRANSFERS)
        assertEquals(Screen.Transfers, nav.current)
        assertTrue(Place(Tab.TRANSFERS, Screen.Settings) in nav.open)
        assertTrue(nav.back())
        assertEquals(Screen.Settings, nav.current)
        assertEquals(Offset(5f, 6f), nav.landing)
        assertTrue(nav.back())
        assertEquals(Screen.Transfers, nav.current)
        assertEquals(Spot("menu"), nav.returning)
        assertTrue(nav.back())
        assertEquals(game, nav.current)
    }

    @Test fun whatsChosenToPatchLastsAsLongAsThePage() {
        val nav = inGame()
        val at = nav.place
        val chosen = nav.patching(at, 1).apply { wanted = app.rommsync.ui.Goes.BOTH }
        nav.jump(Tab.TRANSFERS)
        nav.back()
        assertEquals(at, nav.place)
        assertTrue(chosen === nav.patching(at, 1))
        // The same game open in another tab, or another game's file, is patched on its own.
        assertTrue(chosen !== nav.patching(at.copy(tab = Tab.HOME), 1))
        assertTrue(chosen !== nav.patching(at, 2))
    }

    @Test fun unsavedChangesHoldEveryWayOut() {
        val moves = listOf<(Nav) -> Unit>({ it.back() }, { it.show(Tab.SAVES) }, { it.jump(Tab.TRANSFERS) }, { it.tab(Tab.PLATFORMS) }, { it.step(1) }, { it.go(Screen.Settings, Spot("menu")) })
        moves.forEach { move ->
            val plain = inGame().also(move)
            val nav = inGame().apply { unsaved = place }
            val before = nav.place
            move(nav)
            assertEquals(before, nav.place)
            nav.leaving!!()
            assertEquals(plain.place, nav.place)
        }
        // The tab that's open already, and another screen's changes.
        val nav = inGame().apply { unsaved = place; show(tab) }
        assertEquals(null, nav.leaving)
        nav.unsaved = Place(Tab.SAVES, Tab.SAVES.root)
        nav.back()
        assertEquals(null, nav.leaving)
        // Disconnecting doesn't ask.
        inGame().run { unsaved = place; reset(); assertEquals(Tab.HOME, tab); assertEquals(null, leaving) }
    }

    @Test fun aScreenStartsWhereWhatOpenedItLeadsOnlyAsItOpens() {
        val nav = Nav()
        fun open() = nav.go(Screen.Settings, Spot("saveSettings"))
        nav.tab(Tab.SAVES); open()
        assertEquals("saveSettings", nav.arriving?.place)
        nav.arrived()
        assertEquals(null, nav.arriving)
        nav.go(Screen.SaveFolders, Spot("saveFolders")); nav.back()
        assertEquals("come back to", null, nav.arriving)
        nav.back(); open()
        assertEquals("opened again", "saveSettings", nav.arriving?.place)
        nav.show(Tab.HOME); nav.show(Tab.SAVES)
        assertEquals("in a tab shown again", null, nav.arriving)
    }
}
