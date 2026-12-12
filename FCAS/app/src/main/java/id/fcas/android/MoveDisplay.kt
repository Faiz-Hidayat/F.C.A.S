package id.fcas.android

import id.fcas.core.ChessPosition
import id.fcas.core.StockfishEngine
import kotlin.math.roundToInt

internal fun moveHint(uci: String, san: String, state: FcasSession.State, preferSan: Boolean = true): String? =
    when (state.settings.hint) {
        AnalysisSettings.Hint.FULL -> if (preferSan) san else uci
        AnalysisSettings.Hint.PIECE -> {
            val piece = ChessPosition.square(uci.take(2))?.let { state.pieces?.getOrNull(it) }?.lowercaseChar()
            val name = when (piece) {
                'k' -> "Raja"
                'q' -> "Ratu"
                'r' -> "Benteng"
                'b' -> "Gajah"
                'n' -> "Kuda"
                'p' -> "Pion"
                else -> "Bidak"
            }
            "$name ${uci.take(2)}"
        }
        AnalysisSettings.Hint.TARGET -> uci.drop(2).take(2)
        AnalysisSettings.Hint.NONE -> null
    }

internal fun lineCaption(line: StockfishEngine.Line, state: FcasSession.State, max: Int, preferSan: Boolean = true): String? {
    val move = line.pv.firstOrNull() ?: return null
    if (state.settings.hint != AnalysisSettings.Hint.FULL) {
        return moveHint(move, line.san.firstOrNull() ?: move, state, preferSan)
    }
    return (if (preferSan) line.san else line.pv).take(max).joinToString(" ")
}

internal fun bookMoveCaption(uci: String, san: String, share: Float, state: FcasSession.State, preferSan: Boolean = true): String? =
    moveHint(uci, san, state, preferSan)?.let { "$it ${(share * 100).roundToInt()}%" }
