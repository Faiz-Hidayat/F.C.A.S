package id.fcas.core

import kotlin.math.exp
import kotlin.math.roundToInt

internal object MoveReview {
    enum class Quality(val label: String) {
        BOOK("Buku"), BEST("Terbaik"), EXCELLENT("Sangat baik"), GOOD("Baik"),
        INACCURACY("Kurang akurat"), MISTAKE("Kesalahan"), BLUNDER("Blunder")
    }

    data class Pending(
        val ply: Int,
        val san: String,
        val played: String,
        val white: Boolean,
        val root: StockfishEngine.Search,
        val source: String,
        val inBook: Boolean
    )

    data class Entry(
        val ply: Int,
        val san: String,
        val white: Boolean,
        val quality: Quality,
        val loss: Int?,
        val reference: ChessGame.Record?
    ) {
        val accuracy: Int? get() = loss?.let { (100 * exp(-it / 180.0)).roundToInt() }
    }

    fun assess(move: Pending, after: StockfishEngine.Search?): Entry? {
        if (move.root.restricted || move.root.policyTimedOut) return null
        val reference = move.root.pv.takeIf { it.isNotEmpty() }?.let { ChessGame.Record(move.source, it) }
        fun entry(quality: Quality, loss: Int?) =
            Entry(move.ply, move.san, move.white, quality, loss, reference)
        if (move.inBook) return entry(Quality.BOOK, null)
        val before = move.root.positionScore ?: return null
        val selected = move.root.lines.firstOrNull { it.pv.firstOrNull() == move.played }
        val next = after?.positionScore
        val delta = if (selected != null && selected.probability == null) {
            qualityScore(before) - qualityScore(selected.evaluation)
        } else if (next != null) {
            qualityScore(before) + qualityScore(next)
        } else if (move.root.bestMove == move.played) 0 else return null
        val loss = delta.coerceAtLeast(0)
        val quality = when {
            move.root.bestMove == move.played && loss <= 20 -> Quality.BEST
            loss <= 30 -> Quality.EXCELLENT
            loss <= 65 -> Quality.GOOD
            loss <= 120 -> Quality.INACCURACY
            loss <= 240 -> Quality.MISTAKE
            else -> Quality.BLUNDER
        }
        return entry(quality, loss)
    }

    private fun qualityScore(score: StockfishEngine.Score): Int {
        if (!score.mate) return score.amount.coerceIn(-1000, 1000)
        return if (score.amount > 0) 1400 else -1400
    }
}
