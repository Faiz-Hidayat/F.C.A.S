package id.fcas.android

import id.fcas.core.ChessGame
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FcasSessionStateTest {
    @Test
    fun holdsAnOldPositionAcrossNewGameAndPreviewBoundaries() {
        val state = FcasSession.State(fen = ChessGame.START_FEN, liveGameId = 7)
        val capture = CaptureService.State(active = true, gameId = 7, following = true, stable = true,
            trackedFen = ChessGame.START_FEN)
        assertTrue(state.ready(capture))
        assertFalse(state.ready(capture.copy(gameId = 8)))
        assertFalse(state.ready(capture.copy(following = false, readingPreview = true)))
        assertFalse(state.ready(capture.copy(following = false, darkCapture = true)))
        assertTrue(state.copy(liveGameId = 8).ready(capture.copy(gameId = 8)))
    }
}
