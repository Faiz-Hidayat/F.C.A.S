package id.fcas.core

import kotlin.math.abs
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BoardLocatorTest {
    @Test
    fun findsSmallBoardInsideTallScreenshot() {
        val expected = BoardLocator.Bounds(236, 898, 236)
        val pixels = scene(709, 1536, expected)
        // The selection from an earlier crop brightens several inner tiles.
        for (y in 945 until 1021) for (x in 304 until 386) {
            val tile = (y - expected.top) * 8 / expected.size + (x - expected.left) * 8 / expected.size
            pixels[y * 709 + x] = if (tile % 2 == 0) 0xffb0b19b.toInt() else 0xff5b7041.toInt()
        }
        assertBounds(expected, BoardLocator.find(pixels, 709, 1536), 2)
    }

    @Test
    fun locatesBoardAtScreenEdgeAndInLandscape() {
        val fullFrame = BoardLocator.Bounds(0, 0, 320)
        assertBounds(fullFrame, BoardLocator.find(scene(320, 320, fullFrame), 320, 320), 1)
        val atRight = BoardLocator.Bounds(487, 57, 269)
        assertBounds(atRight, BoardLocator.find(scene(820, 420, atRight), 820, 420), 2)
    }

    @Test
    fun rejectsBarsAndNonChessLattices() {
        val width = 448
        val height = 480
        val bars = IntArray(width * height) { if (it / width / 24 % 2 == 0) LIGHT else DARK }
        assertNull(BoardLocator.find(bars, width, height))
        val square = BoardLocator.Bounds(52, 52, 340)
        assertNull(BoardLocator.find(scene(width, height, square, 6), width, height))
        assertNull(BoardLocator.find(scene(width, height, square, 10), width, height))
    }

    @Test
    fun realignsDriftWithoutSwitchingToTheOtherBoard() {
        val width = 720
        val height = 950
        val expected = BoardLocator.Bounds(56, 171, 328)
        val other = BoardLocator.Bounds(115, 522, 415)
        val pixels = scene(width, height, expected)
        val second = scene(width, height, other)
        for (row in other.top until other.top + other.size) {
            second.copyInto(pixels, row * width + other.left, row * width + other.left, row * width + other.left + other.size)
        }
        val old = expected.copy(left = expected.left - 7, top = expected.top + 6, size = expected.size + 2)
        assertBounds(expected, BoardLocator.near(old, width, height) { x, y -> pixels[y * width + x] }, 2)
    }

    @Test
    fun findsTheSourceWhenACleanerThumbnailOverlapsItsBottom() {
        val width = 709
        val height = 1536
        val source = BoardLocator.Bounds(5, 352, 698)
        val panel = BoardLocator.Bounds(205, 1088, 298)
        val pixels = scene(width, height, source)
        for (row in 1014..1060) for (x in 151..557) pixels[row * width + x] = 0xff222629.toInt()
        val secondary = scene(width, height, panel)
        for (row in panel.top until panel.top + panel.size) {
            secondary.copyInto(pixels, row * width, row * width, (row + 1) * width)
        }
        assertBounds(source, BoardLocator.find(pixels, width, height), 2)
    }

    private fun assertBounds(expected: BoardLocator.Bounds, actual: BoardLocator.Bounds?, tolerance: Int) {
        assertNotNull("Expected $expected", actual)
        val result = checkNotNull(actual)
        assertTrue("Expected $expected, got $result", abs(expected.left - result.left) <= tolerance &&
            abs(expected.top - result.top) <= tolerance && abs(expected.size - result.size) <= tolerance)
    }

    private fun scene(width: Int, height: Int, board: BoardLocator.Bounds, tiles: Int = 8): IntArray {
        val pixels = IntArray(width * height) { 0xff222629.toInt() }
        for (row in 0 until board.size) for (col in 0 until board.size) {
            val parity = (row * tiles / board.size + col * tiles / board.size) % 2
            pixels[(board.top + row) * width + board.left + col] = if (parity == 0) LIGHT else DARK
        }
        return pixels
    }

    private companion object {
        val LIGHT = 0xff666b58.toInt()
        val DARK = 0xff394329.toInt()
    }
}
