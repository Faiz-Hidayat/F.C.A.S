package id.fcas.core

import org.junit.Assert.assertEquals
import org.junit.Test

class MoveReviewTest {
    @Test
    fun comparesMoverEvaluationAcrossTurns() {
        val line = StockfishEngine.Line(1, 12, StockfishEngine.Score(90, false), listOf("e2e4"))
        val predicted = StockfishEngine.Search("e2e4", listOf(line), null, 200)
        val nextLine = StockfishEngine.Line(1, 12, StockfishEngine.Score(60, false), listOf("e7e5"))
        val next = StockfishEngine.Search("e7e5", listOf(nextLine), null, 200)
        val pending = MoveReview.Pending(1, "Nh3", "g1h3", true, predicted, ChessGame.START_FEN, false)
        val quality = checkNotNull(MoveReview.assess(pending, next))
        assertEquals(150, quality.loss)
        assertEquals(MoveReview.Quality.MISTAKE, quality.quality)
    }

    @Test
    fun prioritizesKnownBookMove() {
        val result = StockfishEngine.Search(null, emptyList(), null, 0)
        val pending = MoveReview.Pending(1, "e4", "e2e4", true, result, ChessGame.START_FEN, true)
        assertEquals(MoveReview.Quality.BOOK, MoveReview.assess(pending, null)?.quality)
    }
}
