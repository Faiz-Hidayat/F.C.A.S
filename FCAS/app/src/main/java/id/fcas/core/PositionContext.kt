package id.fcas.core

import com.github.bhlangonijr.chesslib.Board
import com.github.bhlangonijr.chesslib.Square
import com.github.bhlangonijr.chesslib.move.Move
import kotlin.math.abs

object PositionContext {
    enum class Source { LABEL, LAST_MOVE, CHECK, PREVIOUS, OPENING }
    data class Observation(val fen: String, val source: Source? = null)
    private data class Highlight(val square: Int, val delta: List<Int>, val base: List<Int>)
    internal data class LastMove(val from: Int, val to: Int) {
        private fun name(square: Int) = "${'a' + square % 8}${8 - square / 8}"
        val uci get() = name(from) + name(to)
        fun matches(move: String) = move.startsWith(uci)
    }
    private data class Castle(val king: LastMove, val rook: LastMove, val right: Char) {
        val squares = setOf(king.from, king.to, rook.from, rook.to)
        val turn = if (right.isUpperCase()) 'w' else 'b'
        private val kingPiece = if (turn == 'w') 'K' else 'k'
        private val rookPiece = if (turn == 'w') 'R' else 'r'

        fun after(prior: String): String? {
            if (prior[king.from] != kingPiece || prior[rook.from] != rookPiece ||
                prior[king.to] != '.' || prior[rook.to] != '.') return null
            return moved(prior, king.to, rook.to, king.from, rook.from)
        }

        fun before(after: String): String? {
            if (after[king.from] != '.' || after[rook.from] != '.' ||
                after[king.to] != kingPiece || after[rook.to] != rookPiece) return null
            return moved(after, king.from, rook.from, king.to, rook.to)
        }

        private fun moved(pieces: String, kingSquare: Int, rookSquare: Int, emptyKing: Int, emptyRook: Int): String =
            pieces.toCharArray().apply {
                this[kingSquare] = kingPiece
                this[rookSquare] = rookPiece
                this[emptyKing] = '.'
                this[emptyRook] = '.'
            }.concatToString()

        fun legalResult(after: String): Boolean {
            val prior = before(after) ?: return false
            val fen = "${ChessPosition.placement(prior)} $turn $right - 0 1"
            if (runCatching { ChessPosition.validate(fen) }.isFailure) return false
            val board = Board().apply { loadFromFen(fen) }
            return board.legalMoves().any { it.toString() == king.uci }
        }
    }
    private val castles = listOf(
        Castle(LastMove(60, 62), LastMove(63, 61), 'K'),
        Castle(LastMove(60, 58), LastMove(56, 59), 'Q'),
        Castle(LastMove(4, 6), LastMove(7, 5), 'k'),
        Castle(LastMove(4, 2), LastMove(0, 3), 'q')
    )

    private val whiteLabel = Regex("\\b(?:white to (?:move|play)|giliran putih|putih (?:jalan|bermain))\\b")
    private val blackLabel = Regex("\\b(?:black to (?:move|play)|giliran hitam|hitam (?:jalan|bermain))\\b")

    fun parseLabel(text: String): Char? {
        val normalized = text.lowercase().replace(Regex("\\s+"), " ")
        val white = whiteLabel.containsMatchIn(normalized)
        val black = blackLabel.containsMatchIn(normalized)
        return if (white == black) null else if (white) 'w' else 'b'
    }

    internal fun firstMove(reading: BoardVision.Reading, backgrounds: IntArray): ChessGame.Record? {
        if (reading.reviewSquares.isNotEmpty()) return null
        val last = highlightedMove(reading, backgrounds) ?: return null
        if (BoardVision.START[last.from] !in "PN" || reading.pieces[last.to] != BoardVision.START[last.from]) return null
        val opening = ChessGame.Record(ChessGame.START_FEN, listOf(last.uci))
        val position = runCatching { opening.positions().last() }.getOrNull() ?: return null
        return opening.takeIf { ChessPosition.decode(position.substringBefore(' ')) == reading.pieces }
    }

    fun observe(
        reading: BoardVision.Reading, backgrounds: IntArray, shownTurn: Char?, previousFen: String?,
        verifiedStart: Boolean = false
    ): Observation = observe(reading, highlightedMove(reading, backgrounds), shownTurn, previousFen, verifiedStart)

    internal fun observe(
        reading: BoardVision.Reading, lastMove: LastMove?, shownTurn: Char?, previousFen: String?,
        verifiedStart: Boolean = false
    ): Observation {
        val pieces = reading.pieces
        val placement = ChessPosition.placement(pieces)
        val preserved = previousFen?.let { runCatching { ChessPosition.validate(it) }.getOrNull() }
        if (preserved != null && preserved.substringBefore(' ') == placement) {
            return Observation(preserved, Source.PREVIOUS)
        }
        if (verifiedStart && preserved == null && pieces == BoardVision.START) return Observation(ChessGame.START_FEN)
        fun fen(turn: Char) = "$placement $turn - - 0 1"
        fun legal(turn: Char) = runCatching { ChessPosition.validate(fen(turn)) }.isSuccess
        val whiteLegal = legal('w')
        val blackLegal = legal('b')
        if (shownTurn == 'w' && whiteLegal || shownTurn == 'b' && blackLegal) {
            return Observation(fen(checkNotNull(shownTurn)), Source.LABEL)
        }
        if (whiteLegal != blackLegal) return Observation(fen(if (whiteLegal) 'w' else 'b'), Source.CHECK)
        if (whiteLegal && blackLegal) {
            val inferred = lastMove?.let { move ->
                castles.firstOrNull { it.king == move && it.legalResult(pieces) }?.turn
                    ?: legalMover(pieces, move.from, move.to)
            }
            if (inferred != null) return Observation(fen(if (inferred == 'w') 'b' else 'w'), Source.LAST_MOVE)
        }
        return Observation(fen('?'))
    }

    internal fun castleTransition(previous: String, reading: BoardVision.Reading): LastMove? =
        castles.firstOrNull {
            it.squares.none(reading.reviewSquares::contains) && it.before(reading.pieces) == previous &&
                it.legalResult(reading.pieces)
        }?.king

    internal fun reconcileCastle(
        previous: String, reading: BoardVision.Reading, isLegal: (String) -> Boolean
    ): BoardVision.Reading? = castles.mapNotNull { castle ->
        val (king, rook) = castle
        if (castle.squares.none(reading.reviewSquares::contains) ||
            listOf(king.from, rook.from).any { reading.pieces[it] != '.' || it in reading.reviewSquares }) {
            return@mapNotNull null
        }
        val target = castle.after(previous) ?: return@mapNotNull null
        val matches = target.indices.all {
            target[it] == reading.pieces[it] || it in castle.squares && it in reading.reviewSquares &&
                target[it] in reading.alternatives[it].orEmpty()
        }
        if (!matches || !isLegal(king.uci)) return@mapNotNull null
        BoardVision.Reading(target, reading.reviewSquares - castle.squares, reading.alternatives - castle.squares)
    }.singleOrNull()

    internal fun directionalMove(reading: BoardVision.Reading, colors: IntArray): Boolean {
        val hint = highlightedMove(reading, colors) ?: return false
        if (castles.any { it.king == hint && it.legalResult(reading.pieces) }) return true
        return reading.pieces[hint.to] in "Pp" && legalMover(reading.pieces, hint.from, hint.to) != null
    }

    internal fun highlightedMove(reading: BoardVision.Reading, colors: IntArray): LastMove? {
        require(colors.size == 64)
        val groups = (0..1).map { parity -> colors.indices.filter { (it / 8 + it % 8) % 2 == parity } }
        val shifts = intArrayOf(16, 8, 0)
        val bases = groups.map { ids -> shifts.map { shift -> ids.map { colors[it] ushr shift and 255 }.sorted()[16] } }
        val highlights = mutableListOf<Highlight>()
        for ((parity, ids) in groups.withIndex()) {
            var inliers = 0
            for (square in ids) {
                val delta = shifts.mapIndexed { i, shift -> (colors[square] ushr shift and 255) - bases[parity][i] }
                val change = delta.sumOf { abs(it) }
                if (change <= 27) inliers++
                if (change >= 38) highlights += Highlight(square, delta, bases[parity])
            }
            if (inliers < 25) return null
        }
        val castle = castles.filter { candidate ->
            candidate.squares.none(reading.reviewSquares::contains) &&
                listOf(candidate.king, candidate.rook).any { move ->
                    val from = highlights.firstOrNull { it.square == move.from }
                    val to = highlights.firstOrNull { it.square == move.to }
                    from != null && to != null && sameTint(from, to) && highlights.none {
                        it.square !in candidate.squares && (sameTint(it, from) || sameTint(it, to))
                    }
                } && candidate.legalResult(reading.pieces)
        }.singleOrNull()
        if (castle != null) return castle.king
        // Occupied squares with a large sprite can also be color outliers.
        // Use one matched tint pair and reject competing highlights of that tint.
        var move: LastMove? = null
        for (source in highlights) {
            if (reading.pieces[source.square] != '.' || source.square in reading.reviewSquares) continue
            for (destination in highlights) {
                if (reading.pieces[destination.square] == '.' || destination.square in reading.reviewSquares ||
                    !sameTint(source, destination)) continue
                if (highlights.any { it != source && it != destination && (sameTint(it, source) || sameTint(it, destination)) }) continue
                if (move != null) return null
                move = LastMove(source.square, destination.square)
            }
        }
        return move
    }

    private fun sameTint(a: Highlight, b: Highlight): Boolean {
        val dot = a.delta.indices.sumOf { a.delta[it] * b.delta[it] }.toDouble()
        val powerA = a.delta.sumOf { it * it }
        val powerB = b.delta.sumOf { it * it }
        if (dot > 0 && dot * dot >= .54 * powerA * powerB && maxOf(powerA, powerB) <= 4 * minOf(powerA, powerB)) return true

        // A highlight can blend with each square or replace both backgrounds with a solid color.
        val contrast = a.base.indices.map { a.base[it] - b.base[it] }
        val observed = contrast.indices.map { contrast[it] + a.delta[it] - b.delta[it] }
        val basePower = contrast.sumOf { it * it }
        if (basePower < 1024) return false
        val remaining = contrast.indices.sumOf { contrast[it] * observed[it] }.toDouble() / basePower
        return remaining in -0.04..0.8 && contrast.indices.all { channel ->
            abs(observed[channel] - remaining * contrast[channel]) <= 14 &&
                a.base[channel] + a.delta[channel] / (1 - remaining) in -14.0..269.0
        }
    }

    private fun legalMover(pieces: String, from: Int, to: Int): Char? {
        val piece = pieces[to]
        val white = piece.isUpperCase()
        val turn = if (white) 'w' else 'b'
        fun square(index: Int) = Square.valueOf("${'A' + index % 8}${8 - index / 8}")
        val move = Move(square(from), square(to))
        val board = Board()
        val prior = pieces.toCharArray().apply { this[from] = piece }
        for (captured in if (white) ".pnbrq" else ".PNBRQ") {
            prior[to] = captured
            val candidate = "${ChessPosition.placement(prior.concatToString())} $turn - - 0 1"
            if (runCatching { ChessPosition.validate(candidate) }.isFailure) continue
            board.loadFromFen(candidate)
            if (move in board.legalMoves()) return turn
        }
        return null
    }
}
