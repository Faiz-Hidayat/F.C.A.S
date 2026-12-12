package id.fcas.core

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BoardVisionTest {
    @Test
    fun aPreviewAfterE4IdentifiesTheSourceOrientationIndependentlyOfTheDefault() {
        val vision = BoardVision.generic(File("src/main/assets/acas-model/model.bin").readBytes())
        val fen = ChessGame.Record(ChessGame.START_FEN, listOf("e2e4")).positions().last()
        val placement = ChessPosition.decode(fen.substringBefore(' '))
        val pixels = IntArray(BoardVision.SIDE * BoardVision.SIDE)
        for (whiteAtBottom in listOf(true, false)) {
            val input = BoardVision.Reading(if (whiteAtBottom) placement else placement.reversed(), emptySet())
            val verified = vision.verifySource(pixels, input, assumedWhiteAtBottom = true, inferOrientation = true)
            assertEquals(whiteAtBottom, verified.whiteAtBottom)
            assertEquals(placement, verified.reading.pieces)
        }
        val manual = BoardVision.Reading(placement, emptySet())
        val side = vision.verifySource(pixels, manual, assumedWhiteAtBottom = false, inferOrientation = false)
        assertFalse(side.whiteAtBottom)
    }

    @Test
    fun learnsStartingPiecesWithBeveledSquaresAndOneTexturedEmptySquare() {
        val side = BoardVision.SIDE
        val pixels = IntArray(side * side) { index ->
            val x = index % side
            val y = index / side
            val square = y / 40 * 8 + x / 40
            val localX = x % 40
            val localY = y % 40
            val light = (x / 40 + y / 40) % 2 == 0
            val kind = BoardVision.START[square]
            val width = when (kind.lowercaseChar()) {
                'p' -> 10
                'r' -> 20
                'n' -> 16
                'b' -> 13
                'q' -> 22
                else -> 26
            }
            when {
                localX in 0..3 || localX in 36..39 || localY in 0..3 || localY in 36..39 ->
                    if (light) 0xff6b6347.toInt() else 0xffe2e4d0.toInt()
                kind != '.' && localY in (30 - width)..31 && localX in (20 - width / 2)..(20 + width / 2) ->
                    if (kind.isUpperCase()) 0xfffdfaf6.toInt() else 0xff282422.toInt()
                light -> 0xffcecab3.toInt()
                else -> 0xff727f6d.toInt()
            }
        }
        // An engraved diagonal on d5 has contrast but much less area than a piece.
        for (i in 0..17) {
            val offset = 4 + i * 31 / 17
            pixels[(120 + offset) * side + 120 + offset] = 0xff45403c.toInt()
        }
        val startingPosition = BoardVision.startingPattern(pixels)
        assertNotNull(startingPosition)
        val calibrated = checkNotNull(startingPosition)
        assertTrue(calibrated.whiteAtBottom)
        val reading = calibrated.vision.read(pixels, true)
        assertEquals(BoardVision.START, reading.pieces)
        assertTrue(reading.reviewSquares.isEmpty())

        val stream = calibrated.vision.streaming(true)
        assertEquals(64, stream.read(pixels).reclassified)
        assertEquals(0, stream.read(pixels).reclassified)
        stream.invalidate()
        val reread = stream.read(pixels)
        assertEquals(64, reread.reclassified)
        assertEquals(reading, reread.reading)

        val fromPreview = calibrated.vision.streaming(true)
        fromPreview.seedVerified(pixels, reading.pieces)
        assertEquals(BoardVision.FrameReading(reading, 0), fromPreview.read(pixels))

        // A real piece on the same center square still rules out a starting-position seed.
        for (y in 0..39) for (x in 0..39) pixels[(120 + y) * side + 120 + x] = pixels[(240 + y) * side + 120 + x]
        val changed = fromPreview.read(pixels)
        assertEquals(1, changed.reclassified)
        assertEquals(calibrated.vision.read(pixels, true), changed.reading)
        assertNull(BoardVision.startingPattern(pixels))
    }
}
