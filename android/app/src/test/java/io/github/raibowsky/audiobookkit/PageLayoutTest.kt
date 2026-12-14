package io.github.raibowsky.audiobookkit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PageLayoutTest {
    private fun lines(paragraph: Int, count: Int, height: Int = 20) = (0 until count).asSequence().map {
        PagePart(paragraph, it * 10, it * 10 + 10, it * height, (it + 1) * height)
    }

    @Test fun exactFitIncludesLastLineAndGapOnlyBetweenParagraphs() {
        val pages = paginate(lines(0, 1, 25) + lines(1, 2) + lines(2, 1), height = 70, gap = 5)
        assertEquals(2, pages.size)
        assertEquals(listOf(PagePart(0, 0, 10, 0, 25), PagePart(1, 0, 20, 0, 40, y = 30)), pages[0])
        assertEquals(listOf(PagePart(2, 0, 10, 0, 20)), pages[1])
    }

    @Test fun longParagraphSplitDoesNotSkipOrDuplicateAnyLines() {
        val pages = paginate(lines(0, 1) + lines(1, 7), height = 65, gap = 5)
        assertEquals(listOf(
            PagePart(1, 0, 20, 0, 40, y = 25),
            PagePart(1, 20, 50, 40, 100),
            PagePart(1, 50, 70, 100, 140),
        ), pages.flatten().filter { it.paragraph == 1 })
    }

    @Test fun tinyWindowsStillAdvanceOneLineAtATime() {
        val pages = paginate(lines(0, 2, 50), height = 30, gap = 6)
        assertEquals(2, pages.size)
        assertTrue(pages.all { it.single().y == 0 })
        assertTrue(paginate(emptySequence(), 10, 0).isEmpty())
    }

    @Test fun changingWindowHeightPreservesTextOrderWithoutOverlappingBlocks() {
        val input = lines(0, 2, 37) + lines(1, 14, 23) + lines(2, 1, 29) + lines(3, 4, 19)
        val original = input.map { it.paragraph to it.start }.toList()
        for (height in 37..430) {
            val pages = paginate(input, height, gap = 11)
            val restored = pages.flatten().flatMap { part ->
                (part.start until part.end step 10).map { part.paragraph to it }
            }
            assertEquals(original, restored)
            pages.forEach { page ->
                assertEquals(0, page.first().y)
                page.zipWithNext().forEach { (above, below) ->
                    assertEquals(above.y + above.bottom - above.top + 11, below.y)
                }
                assertTrue(page.last().run { y + bottom - top <= height })
            }
        }
    }

    @Test fun splitsWithinSentenceResumeAtCorrespondingTimeAndPage() {
        val paragraph = Paragraph(1, listOf(
            Sentence(Entry("a", 1, "甲乙", 1.0, 3.0), "甲乙"),
            Sentence(Entry("b", 1, "丙丁戊己", 3.5, 9.5), "丙丁戊己"),
        ))
        assertEquals(1.0, paragraph.timeAtOffset(-2), 0.001)
        assertEquals(3.5, paragraph.timeAtOffset(2), 0.001)
        assertEquals(6.5, paragraph.timeAtOffset(4), 0.001)
        val starts = doubleArrayOf(1.0, 3.5, 6.5)
        assertEquals(0, starts.pageAt(0.0))
        assertEquals(1, starts.pageAt(6.49))
        assertEquals(2, starts.pageAt(6.5))
        assertEquals(2, starts.pageAt(10.0))
    }

    @Test fun reflowFindsTheSamePassageEvenIfPlayerTruncatedTheMilliseconds() {
        val portrait = doubleArrayOf(0.0, 12.46875, 23.5)
        val landscape = doubleArrayOf(0.0, 7.25, 11.1, 17.5)
        val largeFont = doubleArrayOf(0.0, 4.1, 8.2, 12.46875, 17.5)
        val paused = (portrait[1] * 1000).toLong() / 1000.0
        assertEquals(1, portrait.pageAt(paused))
        assertEquals(2, landscape.pageAt(paused))
        assertEquals(3, largeFont.pageAt(paused))
        assertEquals(2, largeFont.pageAt(paused - 0.01))
    }

    @Test fun followingAudioNeverReportsAManualTurn() {
        val turns = PageTurns(2)
        assertNull(turns.settle(2, null))
        assertEquals(PageTurns.Turn.Follow(3), turns.settle(2, 3))
        assertNull(turns.settle(3, 3))
        assertNull(turns.settle(3, null))
    }

    @Test fun swipingWhileListeningWinsOverSimultaneousAudioChange() {
        val turns = PageTurns(2)
        assertEquals(PageTurns.Turn.Read(1), turns.settle(1, 3))
        assertNull(turns.settle(1, null))
        assertEquals(PageTurns.Turn.Read(0), turns.settle(0, null))
        assertEquals(PageTurns.Turn.Follow(7), turns.settle(0, 7))
        assertNull(turns.settle(7, 7))
    }
}
