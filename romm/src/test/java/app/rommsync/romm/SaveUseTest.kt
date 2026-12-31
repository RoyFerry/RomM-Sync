package app.rommsync.romm

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SaveUseTest {
    private var now = 1_000_000L
    private val use = SaveUse { now }
    private val save = File("/saves/mGBA/Game.srm")

    private fun later() { now += 60_000 }
    private fun read(path: String = save.path) { use.opened(path); use.opened(path); use.closed(path) }
    private fun write(path: String = save.path) { use.opened(path); use.modified(path); use.opened(path); use.written(path) }
    private fun sync(what: File = save) { use.ours(what) { use.opened(what.path); use.modified(what.path); use.written(what.path) }; use.replaced(what); use.closed(what.path) }

    @Test fun aGameThatWasOpenWritesBlind() {
        read(); later(); sync(); later()
        assertFalse(use.writtenBlind(save))
        write()
        assertTrue(use.writtenBlind(save))
        later(); write()
        assertTrue("and what follows is no better", use.writtenBlind(save))
        use.settled(save)
        assertFalse(use.writtenBlind(save))
    }

    @Test fun oneThatKeepsItOpenReadItAsItOpenedIt() {
        read(); later(); sync(); later()
        use.opened(save.path); later(); use.modified(save.path); use.written(save.path)
        assertFalse(use.writtenBlind(save))
        // Open since before the sync, it didn't.
        later(); use.opened(save.path); later(); sync()
        val other = SaveUse { now }
        other.opened(save.path); later(); other.replaced(save); later(); other.modified(save.path); other.written(save.path)
        assertTrue(other.writtenBlind(save))
    }

    @Test fun whatTheAppReadsMeanwhileDoesntHideThatItsOpen() {
        read(); later(); sync(); later()
        // The game keeps it open, and the app looks at it: Android tells of that opening, or only of its closing.
        use.opened(save.path); later()
        use.ours(save) { read() }
        use.closed(save.path); later()
        use.modified(save.path); use.written(save.path)
        assertFalse(use.writtenBlind(save))
    }

    @Test fun aGameStartedRightAfterTheSyncHasReadIt() {
        read(); later(); sync(); now += SaveUse.SOON_MS + 1
        read(); later(); write()
        assertFalse(use.writtenBlind(save))
    }

    @Test fun aClosingToldOfLateIsntAnotherReading() {
        read(); later()
        use.ours(save) { use.opened(save.path); use.modified(save.path); use.written(save.path) }
        use.replaced(save); later()
        // Of the app's own opening, as the storage gets round to it.
        use.closed(save.path); write()
        assertTrue(use.writtenBlind(save))
    }

    @Test fun oneFileOfAFolderIsWrittenWhileAnotherIsRead() {
        val dir = File("/saves/0100")
        read("/saves/0100/main"); later(); sync(dir); later()
        use.opened("/saves/0100/main")
        write("/saves/0100/lock")
        assertFalse(use.writtenBlind(dir))
    }

    @Test fun aGameThatWritesRightAfterTheSyncWritesBlind() {
        read(); later(); sync(); now += SaveUse.SOON_MS + 100
        write()
        assertTrue(use.writtenBlind(save))
    }

    @Test fun oneOpenedAsTheSyncEndedIsCaughtTheNextTime() {
        read(); later(); sync(); now += 100
        // Whose opening this is can't be told.
        write()
        assertFalse(use.writtenBlind(save))
        later(); write()
        assertTrue(use.writtenBlind(save))
    }

    @Test fun twoFilesOfAFolderWrittenAtOnceArentReading() {
        val dir = File("/saves/0100")
        for (modifiedFirst in listOf(true, false)) {
            read("/saves/0100/a"); later(); sync(dir); later()
            use.opened("/saves/0100/a"); use.opened("/saves/0100/b")
            use.modified("/saves/0100/a"); if (modifiedFirst) use.modified("/saves/0100/b")
            use.written("/saves/0100/a")
            if (!modifiedFirst) { assertFalse("it can still turn out either way", use.writtenBlind(dir)); use.modified("/saves/0100/b") }
            use.written("/saves/0100/b")
            assertTrue("$modifiedFirst", use.writtenBlind(dir))
            use.settled(dir)
        }
    }

    @Test fun whatTheAppUnpacksInAFolderIsNeverTheGames() {
        val dir = File("/saves/0100")
        read("/saves/0100/a"); later(); sync(dir)
        // Told of late, and then put in place.
        now += SaveUse.SOON_MS + 100
        write("/saves/0100/.rommsync-0"); use.written("/saves/0100/a", moved = true)
        assertFalse(use.writtenBlind(dir))
        later(); write("/saves/0100/a")
        assertTrue(use.writtenBlind(dir))
    }

    @Test fun anotherFileOpenedBeforeTheSyncDoesntSpeakForWhatCameAfter() {
        val dir = File("/saves/0100")
        read("/saves/0100/a"); later()
        use.opened("/saves/0100/b"); now += 100; sync(dir); now += SaveUse.SOON_MS + 100
        write("/saves/0100/a")
        assertTrue(use.writtenBlind(dir))
    }

    @Test fun openedToWriteButOnlyReadIsRead() {
        read(); later(); sync(); later()
        use.opened(save.path); use.written(save.path)
        later(); write()
        assertFalse(use.writtenBlind(save))
    }

    @Test fun anotherPutInItsPlaceIsWritten() {
        read(); later(); sync(); later()
        // As one that writes beside it first does: it opens nothing here.
        use.written(save.path, moved = true)
        assertTrue(use.writtenBlind(save))
    }

    @Test fun whereNoReadingWasEverSeenNothingIsSaid() {
        sync(); later(); write()
        assertFalse(use.writtenBlind(save))
    }

    @Test fun whatTheAppDoesItselfDoesntCount() {
        read(); later(); sync(); later()
        use.ours(save) { read() }
        now += SaveUse.SOON_MS
        read()
        later(); write()
        assertTrue(use.writtenBlind(save))
    }

    @Test fun aSaveFolderIsReadByAnyOfItsFiles() {
        val dir = File("/saves/0100")
        read("/saves/0100/a/one"); later(); sync(dir); later()
        write("/saves/01000/one")
        assertFalse("another's", use.writtenBlind(dir))
        write("/saves/0100/two")
        assertTrue(use.writtenBlind(dir))
        sync(dir); later(); read("/saves/0100/two"); later(); write("/saves/0100/a/one")
        assertFalse(use.writtenBlind(dir))
    }
}
