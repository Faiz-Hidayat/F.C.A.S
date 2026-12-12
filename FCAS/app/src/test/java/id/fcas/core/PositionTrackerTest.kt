package id.fcas.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PositionTrackerTest {
    @Test
    fun acceptsOnlyDistinctStableFrames() {
        val tracker = PositionTracker("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1")
        val afterE4 = "rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR"
        val reading = reading(afterE4)
        assertEquals(PositionTracker.Status.UNCERTAIN,
            tracker.observe(reading.copy(reviewSquares = setOf(checkNotNull(ChessPosition.square("e4")))), 1).status)
        assertEquals(PositionTracker.Status.WAITING, tracker.observe(reading, 2).status)
        assertEquals(PositionTracker.Status.WAITING, tracker.observe(reading, 2).status)
        val accepted = tracker.observe(reading, 3)
        assertEquals(PositionTracker.Status.ACCEPTED, accepted.status)
        assertEquals("e2e4", accepted.move)
        assertEquals("$afterE4 b KQkq e3 0 1", accepted.fen)
        assertEquals(PositionTracker.Status.UNCHANGED, tracker.observe(reading, 4).status)
    }

    @Test
    fun retainsLastStateAfterAnUnexplainedJump() {
        val tracker = PositionTracker("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1")
        val jumped = reading("rnbqkbnr/pppp1ppp/8/4p3/4P3/5N2/PPPP1PPP/RNBQKB1R")
        assertEquals(PositionTracker.Status.WAITING, tracker.observe(jumped, 1).status)
        val rejected = tracker.observe(jumped, 2)
        assertEquals(PositionTracker.Status.UNMATCHED, rejected.status)
        assertNull(rejected.fen)
        assertEquals(PositionTracker.Status.UNMATCHED, tracker.observe(jumped, 3).status)
        val afterE4 = reading("rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR")
        assertEquals(PositionTracker.Status.WAITING, tracker.observe(afterE4, 4).status)
        assertEquals("e2e4", tracker.observe(afterE4, 5).move)
    }

    @Test
    fun recoversTwoPliesAndPreservesHistory() {
        val tracker = PositionTracker(ChessGame.START_FEN)
        val placement = "rnbqkbnr/pppp1ppp/8/4p3/4P3/8/PPPP1PPP/RNBQKBNR"
        val next = reading(placement)
        assertEquals(PositionTracker.Status.WAITING, tracker.observe(next, 1).status)
        val result = tracker.observe(next, 2)
        assertEquals(PositionTracker.Status.ACCEPTED, result.status)
        assertEquals(listOf("e2e4", "e7e5"), result.moves)
        assertEquals("$placement w KQkq e6 0 2", result.fen)
    }

    @Test
    fun confirmsAQuietFrameAndIgnoresAStaleTimer() {
        val tracker = PositionTracker(ChessGame.START_FEN)
        val e4 = ChessGame.Record(ChessGame.START_FEN, listOf("e2e4")).positions().last()
        assertEquals(PositionTracker.Status.WAITING, tracker.observe(reading(e4.substringBefore(' ')), 10, 100).status)
        assertNull(tracker.settle(10, 244))
        assertNull(tracker.settle(9, 300))
        assertEquals("e2e4", tracker.settle(10, 245)?.move)
        assertEquals(e4, tracker.record.positions().last())
        assertNull(tracker.settle(10, 400))
    }

    @Test
    fun rejectsTransientFrameWhenNewerPixelsReplaceIt() {
        val tracker = PositionTracker(ChessGame.START_FEN)
        val e4 = ChessGame.Record(ChessGame.START_FEN, listOf("e2e4")).positions().last()
        tracker.observe(reading(e4.substringBefore(' ')), 1, 0)
        tracker.observe(reading(ChessGame.START_FEN.substringBefore(' ')), 2, 80)
        assertNull(tracker.settle(1, 145))
        assertNull(tracker.settle(2, 300))
        assertTrue(tracker.record.moves.isEmpty())
    }

    @Test
    fun restoresFourPliesWhenCapturesGiveOneLegalOrder() {
        val record = ChessGame.Record(ChessGame.START_FEN, listOf("e2e4", "d7d5", "e4d5", "d8d5"))
        val positions = record.positions()
        val tracker = PositionTracker(record.seed)
        val target = reading(positions.last().substringBefore(' '))
        tracker.observe(target, 1, 0)
        val accepted = tracker.settle(1, PositionTracker.QUIET_MS)
        assertEquals(PositionTracker.Status.ACCEPTED, accepted?.status)
        assertEquals(record.moves, accepted?.moves)
        assertEquals(positions[3], accepted?.beforeLastMove)
        assertEquals(positions.last(), accepted?.fen)
        assertEquals(record, tracker.record)
    }

    @Test
    fun asksForTurnOnAmbiguousGapAndPreservesTheVerifiedSegment() {
        val record = ChessGame.Record(ChessGame.START_FEN, listOf("e2e4"))
        val tracker = PositionTracker(record.positions().last(), record)
        val target = reading("4k3/8/8/8/3P4/8/8/4K3")
        val colors = { IntArray(64) { if ((it / 8 + it % 8) % 2 == 0) 0xffe2d9b6.toInt() else 0xff7a9b7a.toInt() } }
        tracker.observe(target, 1, 0, colors)
        assertEquals(PositionTracker.Status.UNMATCHED, tracker.settle(1, PositionTracker.QUIET_MS, colors)?.status)
        assertNull(tracker.settle(1, PositionTracker.RESYNC_MS - 1, colors))
        assertEquals(PositionTracker.Status.NEEDS_TURN, tracker.settle(1, PositionTracker.RESYNC_MS, colors)?.status)
        assertNull(tracker.selectTurn(BoardVision.START, 'b'))
        val result = tracker.selectTurn(target.pieces, 'b')
        assertEquals(PositionTracker.Status.RESYNCED, result?.status)
        assertEquals("4k3/8/8/8/3P4/8/8/4K3 b - - 0 1", result?.fen)
        assertEquals(listOf(record), tracker.earlierRecords)
        assertTrue(tracker.record.moves.isEmpty())
    }

    @Test
    fun neverRebasesFromUncertainChangedSquares() {
        val e4 = ChessGame.Record(ChessGame.START_FEN, listOf("e2e4")).positions().last()
        val target = reading(e4.substringBefore(' ')).copy(reviewSquares = setOf(checkNotNull(ChessPosition.square("e4"))))
        val tracker = PositionTracker(ChessGame.START_FEN)
        assertEquals(target.reviewSquares, tracker.observe(target, 1, 10).review)
        assertNull(tracker.settle(1, 1000))
        assertTrue(tracker.record.moves.isEmpty())
    }

    @Test
    fun resolvesOneDisputedSquareOnlyWhenItsEvidenceSupportsAUniqueMove() {
        val expected = ChessGame.Record(ChessGame.START_FEN, listOf("e2e4")).positions().last()
        val square = checkNotNull(ChessPosition.square("e4"))
        val frame = reading(expected.substringBefore(' '))
        val disputed = frame.copy(pieces = frame.pieces.replaceRange(square, square + 1, "B"),
            reviewSquares = setOf(square), alternatives = mapOf(square to setOf('B', 'P')))
        val tracker = PositionTracker(ChessGame.START_FEN)
        assertEquals(PositionTracker.Status.WAITING, tracker.observe(disputed, 1, 0).status)
        assertEquals("e2e4", tracker.settle(1, PositionTracker.QUIET_MS)?.move)
        assertEquals(expected, tracker.fen)

        val unsupported = PositionTracker(ChessGame.START_FEN)
        unsupported.observe(disputed.copy(alternatives = mapOf(square to setOf('B', 'R'))), 1, 0)
        assertEquals(PositionTracker.Status.UNCERTAIN, unsupported.settle(1, PositionTracker.QUIET_MS)?.status)
        assertTrue(unsupported.record.moves.isEmpty())
    }

    @Test
    fun resolvesTwoDisputedSquaresOfAnEnPassantWithoutGuessingAPromotion() {
        val seed = "4k3/8/8/3pP3/8/8/8/4K3 w - d6 0 2"
        val expected = ChessGame.Record(seed, listOf("e5d6")).positions().last()
        val e5 = checkNotNull(ChessPosition.square("e5"))
        val d5 = checkNotNull(ChessPosition.square("d5"))
        val frame = reading(expected.substringBefore(' '))
        val tracker = PositionTracker(seed)
        tracker.observe(frame.copy(pieces = frame.pieces.toCharArray().apply {
            this[e5] = 'B'
            this[d5] = 'n'
        }.concatToString(), reviewSquares = setOf(e5, d5), alternatives = mapOf(e5 to setOf('B', '.'), d5 to setOf('n', '.'))), 1, 0)
        assertEquals("e5d6", tracker.settle(1, PositionTracker.QUIET_MS)?.move)
        assertEquals(expected, tracker.fen)

        val promotionSeed = "4k3/P7/8/8/8/8/8/4K3 w - - 0 1"
        val promotion = reading("Q3k3/8/8/8/8/8/8/4K3")
        val a8 = checkNotNull(ChessPosition.square("a8"))
        val e8 = checkNotNull(ChessPosition.square("e8"))
        val rival = PositionTracker(promotionSeed)
        rival.observe(promotion.copy(pieces = promotion.pieces.replaceRange(e8, e8 + 1, "q"),
            reviewSquares = setOf(a8, e8), alternatives = mapOf(a8 to setOf('Q', 'R'), e8 to setOf('q', 'k'))), 1, 0)
        assertEquals(PositionTracker.Status.UNCERTAIN, rival.settle(1, PositionTracker.QUIET_MS)?.status)
        assertEquals(promotionSeed, rival.fen)
    }

    @Test
    fun reconcilesThreePliesUsingTheAlternateColorOfOneKing() {
        val line = ChessGame.Record(ChessGame.START_FEN, listOf("e2e4", "g8f6", "b1c3"))
        val square = checkNotNull(ChessPosition.square("e8"))
        val fen = line.positions().last()
        val frame = reading(fen.substringBefore(' '))
        val disputed = frame.copy(pieces = frame.pieces.replaceRange(square, square + 1, "K"),
            reviewSquares = setOf(square), alternatives = mapOf(square to setOf('K', 'k')))
        val tracker = PositionTracker(ChessGame.START_FEN)
        tracker.observe(disputed, 1, 0) { highlighted("b1", "c3") }
        val resolved = tracker.settle(1, PositionTracker.QUIET_MS) { highlighted("b1", "c3") }
        assertEquals(line.moves, resolved?.moves)
        assertEquals(fen, tracker.fen)
    }

    @Test
    fun keepsAConfirmedOpeningOnAnOtherwiseIdenticalFrameWithAnAmbiguousKingColor() {
        val opening = ChessGame.Record(ChessGame.START_FEN, listOf("e2e4"))
        val fen = opening.positions().last()
        val tracker = PositionTracker(fen, opening)
        val king = checkNotNull(ChessPosition.square("e8"))
        val frame = reading(fen.substringBefore(' '))
        val disputed = frame.copy(pieces = frame.pieces.replaceRange(king, king + 1, "K"),
            reviewSquares = setOf(king), alternatives = mapOf(king to setOf('K', 'k')))
        assertEquals(PositionTracker.Status.UNCHANGED, tracker.observe(disputed, 1, 0).status)
        assertEquals(fen, tracker.fen)
        assertEquals(opening, tracker.record)
    }

    @Test
    fun retainsTheSharedFenAcrossAmbiguousKnightRoutes() {
        val lead = listOf("e2e4", "g8f6", "b1c3")
        val prefix = ChessGame.Record(ChessGame.START_FEN, lead)
        val line = prefix.copy(moves = lead + listOf("f6g8", "f1c4", "g8h6", "d2d4"))
        val fen = line.positions().last()
        val tracker = PositionTracker(prefix.positions().last(), prefix)
        val frame = reading(fen.substringBefore(' '))
        tracker.observe(frame, 1, 0) { highlighted("d2", "d4") }
        val result = tracker.settle(1, PositionTracker.RESYNC_MS) { highlighted("d2", "d4") }
        assertEquals(PositionTracker.Status.RESYNCED, result?.status)
        assertEquals(fen, result?.fen)
        assertEquals(prefix, tracker.earlierRecords.single())
        assertTrue(tracker.record.moves.isEmpty())
    }

    @Test
    fun legalCastlingCanResolveBothDestinationSquaresFromVisionAlternatives() {
        val seed = "r3k2r/pppppppp/8/8/8/8/PPPPPPPP/R3K2R w KQkq - 0 1"
        val fen = ChessGame.Record(seed, listOf("e1g1")).positions().last()
        val frame = reading(fen.substringBefore(' '))
        val rook = checkNotNull(ChessPosition.square("f1"))
        val king = checkNotNull(ChessPosition.square("g1"))
        val disputed = frame.copy(pieces = frame.pieces.toCharArray().apply {
            this[rook] = 'B'
            this[king] = 'Q'
        }.concatToString(), reviewSquares = setOf(rook, king), alternatives = mapOf(rook to setOf('B', 'R'), king to setOf('Q', 'K')))
        val tracker = PositionTracker(seed)
        tracker.observe(disputed, 1, 0)
        assertEquals("e1g1", tracker.settle(1, PositionTracker.QUIET_MS)?.move)
        assertEquals(fen, tracker.fen)

        val unsupported = PositionTracker(seed)
        val weak = disputed.copy(alternatives = mapOf(rook to setOf('B', 'R'), king to setOf('Q')))
        assertEquals(PositionTracker.Status.UNCERTAIN, unsupported.observe(weak, 1, 0).status)
        assertEquals(seed, unsupported.fen)
    }

    @Test
    fun resyncUsesTheCastleTransitionEvenWhenTheSeedHadNoCastlingMetadata() {
        val seed = "r3k2r/pppppppp/8/8/8/8/PPPPPPPP/R3K2R w - - 0 1"
        val target = "r3k2r/pppppppp/8/8/8/8/PPPPPPPP/R4RK1"
        val tracker = PositionTracker(seed)
        tracker.observe(reading(target), 1, 0, ::boardColors)
        val found = tracker.settle(1, PositionTracker.RESYNC_MS, ::boardColors)
        assertEquals(PositionTracker.Status.RESYNCED, found?.status)
        assertEquals("$target b - - 0 1", found?.fen)
        assertNull(tracker.turnCandidate)
    }

    @Test
    fun usesLateHighlightEvidenceToReconnectAnAmbiguousThreePlyGap() {
        val line = ChessGame.Record(ChessGame.START_FEN, listOf("e2e4", "c7c5", "g1f3"))
        val fen = line.positions().last()
        val frame = reading(fen.substringBefore(' '))
        val tracker = PositionTracker(ChessGame.START_FEN)
        tracker.observe(frame, 1, 0, ::boardColors)
        assertEquals(PositionTracker.Status.UNMATCHED, tracker.settle(1, PositionTracker.QUIET_MS, ::boardColors)?.status)
        assertEquals(PositionTracker.Status.NEEDS_TURN, tracker.settle(1, PositionTracker.RESYNC_MS, ::boardColors)?.status)
        val resolved = tracker.observe(frame, 2, 510) { highlighted("g1", "f3") }
        assertEquals(line.moves, resolved.moves)
        assertEquals(fen, resolved.fen)
        assertEquals(line, tracker.record)
    }

    @Test
    fun returningToTheStartingLayoutAfterAGapCannotRestoreCastlingRights() {
        val line = ChessGame.Record(ChessGame.START_FEN, listOf("g1f3", "g8f6", "h1g1", "h8g8", "b1c3", "b8c6",
            "g1h1", "g8h8", "c3b1", "c6b8", "f3g1", "f6g8"))
        val positions = line.positions()
        assertEquals("Qq", positions.last().split(' ')[2])
        val tracker = PositionTracker(positions[6], line.copy(moves = line.moves.take(6)))
        val start = reading(ChessGame.START_FEN.substringBefore(' '))
        tracker.observe(start, 1, 0, ::boardColors)
        assertEquals(PositionTracker.Status.UNMATCHED, tracker.settle(1, PositionTracker.QUIET_MS, ::boardColors)?.status)
        assertEquals(PositionTracker.Status.NEEDS_TURN, tracker.settle(1, PositionTracker.RESYNC_MS, ::boardColors)?.status)
        val resumed = checkNotNull(tracker.selectTurn(start.pieces, 'w'))
        assertEquals("-", resumed.fen?.split(' ')?.get(2))
        assertEquals(6, tracker.earlierRecords.single().moves.size)
    }

    @Test
    fun rewindRestoresExactFenAndIgnoresDuplicateFramesDuringForwardReplay() {
        val line = ChessGame.Record(ChessGame.START_FEN, listOf("e2e4", "c7c5", "g1f3"))
        val positions = line.positions()
        val tracker = PositionTracker(positions.last(), line)
        tracker.toggleHistorySync(waitForSourceMove = true)
        tracker.observe(reading(positions.last().substringBefore(' ')), 1, 0)
        assertEquals(PositionTracker.Status.HISTORY_WAIT, tracker.settle(1, PositionTracker.QUIET_MS)?.status)
        val rewind = reading(positions[1].substringBefore(' '))
        tracker.observe(rewind, 2, 200)
        assertEquals(PositionTracker.Status.RESTORED, tracker.settle(2, 200 + PositionTracker.QUIET_MS)?.status)
        assertEquals(positions[1], tracker.fen)
        assertEquals(listOf("e2e4"), tracker.record.moves)
        assertEquals(line, tracker.exportRecord)
        positions.drop(2).forEachIndexed { i, fen ->
            val frame = reading(fen.substringBefore(' '))
            val frameId = 3L + 2 * i
            val now = 400L + 200 * i
            tracker.observe(frame, frameId, now)
            assertEquals(PositionTracker.Status.ACCEPTED, tracker.settle(frameId, now + PositionTracker.QUIET_MS)?.status)
            assertEquals(PositionTracker.Status.UNCHANGED, tracker.observe(frame, frameId + 1, now + 170).status)
        }
        assertEquals(line, tracker.record)
        assertTrue(tracker.earlierRecords.isEmpty())
    }

    @Test
    fun rewindUsesEvidenceWhenTwoCheckpointsHaveIdenticalPlacements() {
        val line = ChessGame.Record(ChessGame.START_FEN, listOf("g1f3", "g8f6", "f3g1", "f6g8", "d2d4"))
        val positions = line.positions()
        val tracker = PositionTracker(positions.last(), line)
        tracker.toggleHistorySync()
        val start = reading(positions[4].substringBefore(' '))
        tracker.observe(start, 1, 0, ::boardColors)
        assertEquals(PositionTracker.Status.HISTORY_WAIT, tracker.settle(1, PositionTracker.QUIET_MS, ::boardColors)?.status)
        val resolved = tracker.observe(start, 2, 200) { highlighted("f6", "g8") }
        assertEquals(PositionTracker.Status.RESTORED, resolved.status)
        assertEquals(positions[4], resolved.fen)
        assertEquals(line, tracker.exportRecord)
    }

    @Test
    fun rewindCanReconnectAnArchivedLineAfterAutomaticResync() {
        val original = ChessGame.Record(ChessGame.START_FEN, listOf("e2e4", "c7c5"))
        val endpoint = original.positions().last()
        val rebased = "4k3/8/8/8/3P4/8/8/4K3 b - - 0 1"
        val tracker = PositionTracker(rebased, priorRecords = listOf(original))
        tracker.toggleHistorySync(waitForSourceMove = true)
        tracker.observe(reading(endpoint.substringBefore(' ')), 1, 0)
        assertEquals(PositionTracker.Status.RESTORED, tracker.settle(1, PositionTracker.QUIET_MS)?.status)
        assertEquals(endpoint, tracker.fen)
        assertEquals(original, tracker.record)
        assertTrue(tracker.earlierRecords.isEmpty())
    }

    @Test
    fun rereadingTheLastFramePreservesHistoryAndFenMetadata() {
        val record = ChessGame.Record(ChessGame.START_FEN, listOf("e2e4"))
        val fen = record.positions().last()
        val frame = reading(fen.substringBefore(' '))
        val tracker = PositionTracker(fen, record)
        assertEquals(PositionTracker.Status.UNCHANGED, tracker.observe(frame, 1, 0).status)
        tracker.restartObservation()
        assertEquals(PositionTracker.Status.UNCHANGED, tracker.observe(frame, 1, 120).status)
        assertNull(tracker.settle(1, 550))
        assertEquals(record, tracker.record)
        assertEquals(fen, tracker.fen)
    }

    @Test
    fun appendsMissedMovesAfterRereadWithoutDuplicatingTheExistingSegment() {
        val expected = ChessGame.Record(ChessGame.START_FEN, listOf("e2e4", "c7c5", "g1f3"))
        val positions = expected.positions()
        val tracker = PositionTracker(positions[1], expected.copy(moves = expected.moves.take(1)))
        val frame = reading(positions.last().substringBefore(' '))
        tracker.restartObservation()
        assertEquals(PositionTracker.Status.WAITING, tracker.observe(frame, 1, 100).status)
        assertEquals(listOf("c7c5", "g1f3"), tracker.settle(1, 245)?.moves)
        tracker.restartObservation()
        assertEquals(PositionTracker.Status.UNCHANGED, tracker.observe(frame, 1, 400).status)
        assertEquals(expected, tracker.record)
        assertEquals(positions.last(), tracker.fen)
        assertTrue(tracker.earlierRecords.isEmpty())
    }

    @Test
    fun aPreviouslyPlayedUciMoveCanRecurAtAnotherPly() {
        val record = ChessGame.Record(ChessGame.START_FEN, listOf("g1f3", "g8f6", "f3g1", "f6g8", "g1f3"))
        val positions = record.positions()
        val tracker = PositionTracker(record.seed)
        positions.drop(1).forEachIndexed { i, fen ->
            val frame = reading(fen.substringBefore(' '))
            val now = i * 200L
            tracker.observe(frame, i + 1L, now)
            assertEquals(record.moves[i], tracker.settle(i + 1L, now + PositionTracker.QUIET_MS)?.move)
        }
        assertEquals(record, tracker.record)
        assertEquals(positions.last(), tracker.fen)
    }

    @Test
    fun tracksCastlingEnPassantAndPromotion() {
        assertMove("r3k2r/8/8/8/8/8/8/R3K2R w KQkq - 0 1",
            "r3k2r/8/8/8/8/8/8/R4RK1 b kq - 1 1", "e1g1")
        assertMove("4k3/8/8/3pP3/8/8/8/4K3 w - d6 0 2",
            "4k3/8/3P4/8/8/8/8/4K3 b - - 0 2", "e5d6")
        assertMove("7k/P7/8/8/8/8/8/7K w - - 0 1",
            "Q6k/8/8/8/8/8/8/7K b - - 0 1", "a7a8q")
    }

    private fun assertMove(before: String, after: String, move: String) {
        val tracker = PositionTracker(before)
        val next = reading(after.substringBefore(' '))
        assertEquals(PositionTracker.Status.WAITING, tracker.observe(next, 1).status)
        val result = tracker.observe(next, 2)
        assertEquals(PositionTracker.Status.ACCEPTED, result.status)
        assertEquals(move, result.move)
        assertEquals(after, result.fen)
    }

    private fun reading(placement: String) = BoardVision.Reading(ChessPosition.decode(placement), emptySet())

    private fun boardColors() = IntArray(64) {
        if ((it / 8 + it % 8) % 2 == 0) 0xffd6d7b5.toInt() else 0xff8c9d87.toInt()
    }

    private fun highlighted(vararg squares: String) = boardColors().apply {
        squares.map { checkNotNull(ChessPosition.square(it)) }.forEach { square ->
            val rgb = this[square]
            val red = (rgb ushr 16 and 255) - 25
            val green = (rgb ushr 8 and 255) + 8
            val blue = (rgb and 255) - 44
            this[square] = 0xff000000.toInt() or (red shl 16) or (green shl 8) or blue
        }
    }

}
