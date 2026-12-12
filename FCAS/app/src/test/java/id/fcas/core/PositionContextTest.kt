package id.fcas.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PositionContextTest {
    @Test
    fun recognizesAnExplicitTurnAndRejectsConflictingLabels() {
        assertEquals('w', PositionContext.parseLabel("White\nto Move"))
        assertEquals('b', PositionContext.parseLabel("GILIRAN HITAM"))
        assertNull(PositionContext.parseLabel("White to Move\nBlack to Move"))
        val found = PositionContext.observe(read(PUZZLE), colors(), 'w', null)
        assertEquals("$PUZZLE w - - 0 1", ChessPosition.validate(found.fen))
        assertEquals(PositionContext.Source.LABEL, found.source)
    }

    @Test
    fun verifiesLastMoveBeforeUsingHighlightedSquares() {
        val marked = colors().apply {
            this[checkNotNull(ChessPosition.square("a5"))] = 0xff8a9a45.toInt()
            this[checkNotNull(ChessPosition.square("b6"))] = 0xff8b9645.toInt()
        }
        val found = PositionContext.observe(read(GAME), marked, null, null)
        assertEquals("$GAME w - - 0 1", ChessPosition.validate(found.fen))
        assertEquals(PositionContext.Source.LAST_MOVE, found.source)

        val wrong = colors().apply {
            this[checkNotNull(ChessPosition.square("b8"))] = 0xff8a9a45.toInt()
            this[checkNotNull(ChessPosition.square("b6"))] = 0xff8b9645.toInt()
        }
        val noLegalMove = PositionContext.observe(read(GAME), wrong, null, null)
        assertEquals("$GAME ? - - 0 1", noLegalMove.fen)
        assertNull(noLegalMove.source)
    }

    @Test
    fun leavesAnUnknownTurnOpenAndKeepsConfirmedMetadataOnRefresh() {
        val unknown = PositionContext.observe(read(GAME), colors(), null, null)
        assertEquals("$GAME ? - - 0 1", unknown.fen)
        val previous = "$GAME b KQkq - 3 12"
        val refreshed = PositionContext.observe(read(GAME), colors(), null, previous)
        assertEquals(previous, refreshed.fen)
        assertEquals(PositionContext.Source.PREVIOUS, refreshed.source)
    }

    @Test
    fun infersTurnWhenOneKingIsInCheck() {
        val placement = "4k3/8/8/8/8/8/4r3/4K3"
        val result = PositionContext.observe(read(placement), colors(), null, null)
        assertEquals("$placement w - - 0 1", result.fen)
        assertEquals(PositionContext.Source.CHECK, result.source)
    }

    @Test
    fun usesACaptureHighlightWithUnrelatedColorOutliers() {
        val position = "rnbqkbnr/pp2pppp/3p4/8/3pP3/5N2/PPP2PPP/RNBQKB1R"
        val marked = IntArray(64) {
            if ((it / 8 + it % 8) % 2 == 0) 0xffe1e8ce.toInt() else 0xff98a29a.toInt()
        }
        fun mark(square: String, color: Long) { marked[checkNotNull(ChessPosition.square(square))] = color.toInt() }
        mark("c5", 0xff67946d)
        mark("d4", 0xff64956c)
        mark("e8", 0xff36604d)
        mark("e1", 0xffe4d9cb)
        val observed = PositionContext.observe(read(position), marked, null, null)
        assertEquals("$position w - - 0 1", observed.fen)
        assertEquals(PositionContext.Source.LAST_MOVE, observed.source)

        mark("e5", 0xff64956b)
        val ambiguous = PositionContext.observe(read(position), marked, null, null)
        assertEquals("$position ? - - 0 1", ambiguous.fen)
    }

    @Test
    fun detectsHighlightBlendedAcrossDifferentSquareColors() {
        val position = "rnbqkb1r/pppppppp/5n2/8/4P3/2N5/PPPP1PPP/R1BQKBNR"
        val backgrounds = IntArray(64) {
            if ((it / 8 + it % 8) % 2 == 0) 0xffecebd5.toInt() else 0xff7b945a.toInt()
        }.apply {
            this[checkNotNull(ChessPosition.square("b1"))] = 0xfff6f792.toInt()
            this[checkNotNull(ChessPosition.square("c3"))] = 0xffbbc85b.toInt()
        }
        val observation = PositionContext.observe(read(position), backgrounds, null, null)
        assertEquals(PositionContext.Source.LAST_MOVE, observation.source)
        assertEquals("$position b - - 0 1", observation.fen)
    }

    @Test
    fun recognizesBothSidesAndWingsOfCastlingFromKingRookOrFourHighlights() {
        val placement = "r3k2r/pppppppp/8/8/8/8/PPPPPPPP/R3K2R"
        val moves = listOf("e1g1" to "h1f1", "e1c1" to "a1d1", "e8g8" to "h8f8", "e8c8" to "a8d8")
        for ((king, rook) in moves) {
            val turn = if (king[1] == '1') "w" else "b"
            val fen = ChessGame.Record("$placement $turn KQkq - 0 1", listOf(king)).positions().last()
            val reading = read(fen.substringBefore(' '))
            val next = if (turn == "w") "b" else "w"
            check(fen.split(' ')[1] == next)
            for (marks in listOf(king, rook, king + rook)) {
                val backgrounds = colors()
                for (square in marks.chunked(2)) backgrounds[checkNotNull(ChessPosition.square(square))] = 0xff8a9a45.toInt()
                assertEquals("Sorotan $marks", king, PositionContext.highlightedMove(reading, backgrounds)?.uci)
                val result = PositionContext.observe(reading, backgrounds, null, null)
                assertEquals(PositionContext.Source.LAST_MOVE, result.source)
                assertEquals(next, result.fen.split(' ')[1])
            }
        }
    }

    @Test
    fun aCastleHighlightDoesNotValidateCrossingAnAttackedSquare() {
        val frame = read("4k3/8/8/8/5r2/8/8/5RK1")
        val backgrounds = colors().apply {
            for (square in listOf("e1", "g1")) this[checkNotNull(ChessPosition.square(square))] = 0xff8a9a45.toInt()
        }
        assertEquals("?", PositionContext.observe(frame, backgrounds, null, null).fen.split(' ')[1])
    }

    @Test
    fun bootstrapsOnlyAnExactFirstMoveSupportedByItsHighlight() {
        val line = ChessGame.Record(ChessGame.START_FEN, listOf("e2e4"))
        val fen = line.positions().last()
        val placement = fen.substringBefore(' ')
        val backgrounds = colors().apply {
            this[checkNotNull(ChessPosition.square("e2"))] = 0xff8a9a45.toInt()
            this[checkNotNull(ChessPosition.square("e4"))] = 0xff8a9a45.toInt()
        }
        assertEquals(line, PositionContext.firstMove(read(placement), backgrounds))
        assertTrue(fen.endsWith("b KQkq e3 0 1"))
        assertNull(PositionContext.firstMove(read(placement), colors()))
        assertNull(PositionContext.firstMove(read(placement.reversed()), backgrounds))
        assertNull(PositionContext.firstMove(read("rnbqkbnr/pppppppp/8/4P3/3P4/8/PPP2PPP/RNBQKBNR"), backgrounds))
    }

    private fun read(placement: String) = BoardVision.Reading(ChessPosition.decode(placement), emptySet())

    private fun colors() = IntArray(64) {
        if ((it / 8 + it % 8) % 2 == 0) 0xffabb098.toInt() else 0xff5d6b45.toInt()
    }

    private companion object {
        const val PUZZLE = "4k3/R7/7R/8/8/3q1p2/8/4K3"
        const val GAME = "r1bqk1nr/1ppp1ppp/pbn5/8/1PB1P3/P3B3/2PN1PPP/R2QK2R"
    }
}
