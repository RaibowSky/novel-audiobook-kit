package io.github.raibowsky.audiobookkit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ListeningTest {
    private val playing = Listening("book", 4, true)

    @Test fun readingAnotherChapterKeepsAudioTimeAndChapter() {
        val separate = playing.afterReading("book", 5, false)
        assertEquals(playing.copy(linked = false), separate)
        assertEquals(separate, separate.afterReading("book", 3, false))
    }

    @Test fun linkChaptersRequiresSameBookAndOptIn() {
        assertEquals(Listening("book", 5, true), playing.afterReading("book", 5, true))
        assertEquals(playing.copy(linked = false), playing.afterReading("other", 5, true))
    }

    @Test fun browsingDuringPlaybackDoesNotTakeOverUntilPause() {
        val browsing = playing.afterReading("book", 10, false)
        assertTrue(browsing.controlsProgress("book", true))
        assertFalse(browsing.controlsProgress("book", false))
        assertFalse(browsing.controlsProgress("other", true))
    }

    @Test fun textOnlyNeverRestoresAnOldPlayer() {
        assertEquals(null, restorePlayer(true, "book", mapOf("book" to Progress(5, 81.5, 100L))))
        assertEquals(null, restorePlayer(false, null, mapOf("book" to Progress(5, 81.5, 100L))))
    }

    @Test fun coldPlayerTakesTheChapterFromSharedProgress() {
        assertEquals(Listening("book", 11, true),
            restorePlayer(false, "book", mapOf("book" to Progress(11, 42.6, 100L))))
        assertEquals(null, restorePlayer(false, "book", emptyMap()))
    }

    @Test fun matchUsesBookIdAndChapterNumber() {
        val book = Book("book", "新版書名", "", null)
        val chapter = ChapterMeta(4, "第四章", 180.0)
        assertTrue(playing.matches(book, chapter))
        assertFalse(playing.matches(book.copy(id = "other"), chapter))
        assertFalse(playing.matches(book, chapter.copy(num = 5)))
    }

    @Test fun seekingClampsToPlayableRange() {
        assertEquals(0.0, clampPosition(-9.5, 90.0), 0.0)
        assertEquals(89.8, clampPosition(100.0, 90.0), 0.001)
        assertEquals(0.0, clampPosition(5.0, 0.1), 0.0)
        assertEquals(4.375, clampPosition(4.375, 0.0), 0.0)
    }
}
