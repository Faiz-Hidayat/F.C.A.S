package id.fcas.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UciAnalysisTest {
    @Test
    fun labelsTheSamePositionFromEitherPlayersPerspective() {
        val score = StockfishEngine.Score(-180, false)
        assertEquals("-1.80", score.perspectiveLabel(whiteToMove = false, asWhite = false))
        assertEquals("+1.80", score.whiteLabel(whiteToMove = false))
        assertEquals("-1.80", score.copy(amount = 180).perspectiveLabel(whiteToMove = true, asWhite = false))
        assertTrue(score.whiteShare(whiteToMove = false) > .5f)
    }

    @Test
    fun keepsProbabilityAndPositionScoreSeparateFromFusionMoveScore() {
        val engine = object : UciChannel() {
            override fun send(command: String) {
                if (!command.startsWith("go ")) return
                emit("info depth 9 seldepth 18 multipv 1 score cp 26 rootcp 43 pv e2e4 e7e5 prob 36.49")
                emit("info depth 9 seldepth 18 multipv 2 score cp 43 rootcp 43 pv d2d4 d7d5 prob 22.14")
                emit("bestmove e2e4")
            }
            override fun close() = Unit
        }
        val search = UciAnalysis.analyze(engine, ChessGame.START_FEN, StockfishEngine.Options(multiPv = 2),
            null, 1000, null, emptyList()) { false }
        assertEquals("e2e4", search.bestMove)
        assertEquals(2, search.lines.size)
        assertEquals(43, search.positionScore?.amount)
        assertEquals(26, search.bestLine?.evaluation?.amount)
        assertEquals(36.49f, search.bestLine?.probability ?: 0f, .001f)
    }

    @Test
    fun selectedMovesDoNotSupplyTheWholePositionScore() {
        val engine = object : UciChannel() {
            override fun send(command: String) {
                if (!command.startsWith("go ")) return
                emit("info depth 9 score cp 0 rootcp 0 pv g6f6")
                emit("bestmove g6f6")
            }
            override fun close() = Unit
        }
        val search = UciAnalysis.analyze(engine, "7k/5Q2/6K1/8/8/8/8/8 w - - 0 1",
            StockfishEngine.Options(), null, 1000, null, listOf("g6f6")) { false }
        assertTrue(search.restricted)
        assertNull(search.positionScore)
        assertEquals(0, search.moveScore?.amount)
    }

    @Test
    fun aLateMaiaPolicyIsRecoverableAndCanKeepTheObjectivePositionScore() {
        val engine = object : UciChannel() {
            override fun send(command: String) {
                if (!command.startsWith("go ")) return
                emit("info string Fusion: error: Maia wait limit reached. No move suggested.")
                emit("info depth 8 score cp 21 rootcp 21 rootmove e2e4 rootpv e2e4")
                emit("bestmove (none)")
            }
            override fun close() = Unit
        }
        val search = UciAnalysis.analyze(engine, ChessGame.START_FEN, StockfishEngine.Options(),
            null, 1000, null, emptyList()) { false }
        assertTrue(search.policyTimedOut)
        assertNull(search.bestMove)
        assertEquals(21, search.positionScore?.amount)
    }

    @Test
    fun retainsACoherentMultiPvIterationWhenTheLastDepthWasInterrupted() {
        val engine = object : UciChannel() {
            override fun send(command: String) {
                if (!command.startsWith("go ")) return
                emit("info depth 6 multipv 1 score cp 23 pv e2e4")
                emit("info depth 6 multipv 2 score cp 20 pv d2d4")
                emit("info depth 6 multipv 3 score cp 14 pv g1f3")
                emit("info depth 7 multipv 1 score cp 25 pv e2e4")
                emit("bestmove e2e4")
            }
            override fun close() = Unit
        }
        val search = UciAnalysis.analyze(engine, ChessGame.START_FEN, StockfishEngine.Options(multiPv = 3),
            null, 1000, null, emptyList()) { false }
        assertEquals(listOf(6, 6, 6), search.lines.map { it.depth })
        assertEquals("e2e4", search.bestLine?.pv?.firstOrNull())
    }

    @Test
    fun doesNotMixRanksFromSeparateUpdatesAtTheSameDepth() {
        val engine = object : UciChannel() {
            override fun send(command: String) {
                if (!command.startsWith("go ")) return
                emit("info depth 6 multipv 1 score cp 23 pv e2e4")
                emit("info depth 6 multipv 2 score cp 20 pv d2d4")
                emit("info depth 6 multipv 3 score cp 14 pv g1f3")
                emit("info depth 6 multipv 1 score cp 25 pv d2d4")
                emit("bestmove d2d4")
            }
            override fun close() = Unit
        }
        val search = UciAnalysis.analyze(engine, ChessGame.START_FEN, StockfishEngine.Options(multiPv = 3),
            null, 1000, null, emptyList()) { false }
        assertEquals(listOf("d2d4", "e2e4", "g1f3"), search.lines.map { it.pv.first() })
    }
}
