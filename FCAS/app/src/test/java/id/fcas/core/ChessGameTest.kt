package id.fcas.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChessGameTest {
    @Test
    fun exportsStandardStartWithSan() {
        val game = ChessGame.Record(ChessGame.START_FEN, listOf("e2e4", "e7e5", "g1f3"))
        val pgn = game.pgn()
        assertTrue(pgn.endsWith("1. e4 e5 2. Nf3 *\n"))
        assertTrue("[SetUp " !in pgn)
    }

    @Test
    fun exportsCapturedMidgameWithBlackToMoveAndCorrectMoveNumber() {
        val seed = "r3k2r/8/8/8/8/8/8/R3K2R b KQkq - 0 18"
        val pgn = ChessGame.Record(seed, listOf("e8g8", "e1c1")).pgn()
        assertTrue("[SetUp \"1\"]" in pgn)
        assertTrue("[FEN \"$seed\"]" in pgn)
        assertTrue(pgn.endsWith("18... O-O 19. O-O-O *\n"))
    }

    @Test
    fun rendersScoreFromWhitePerspective() {
        val score = StockfishEngine.Score(125, false)
        assertEquals("+1.25", score.whiteLabel(true))
        assertEquals("-1.25", score.whiteLabel(false))
        assertTrue(score.whiteShare(true) > .5f)
        assertTrue(score.whiteShare(false) < .5f)
        assertEquals("Putih menang", StockfishEngine.Score(0, true).whiteLabel(false))
    }

    @Test
    fun replayUsesLegalMovesAndKeepsSideToMove() {
        val record = ChessGame.Record(ChessGame.START_FEN, listOf("e2e4", "e7e5", "e2e3"))
        val positions = record.positions()
        assertEquals(3, positions.size)
        assertEquals(ChessGame.START_FEN, positions[0])
        assertTrue(!ChessGame.whiteToMove(positions[1]))
        assertTrue(ChessGame.whiteToMove(positions[2]))
    }

    @Test
    fun importsPgnWithFenAndBlackToMove() {
        val seed = "r3k2r/8/8/8/8/8/8/R3K2R b KQkq - 0 18"
        val game = ChessGame.Record(seed, listOf("e8g8", "e1c1"))
        val imported = ChessGame.importPgn(game.pgn()).single().record
        assertEquals(game, imported)
        assertEquals(3, imported.positions().size)
    }
}
