package id.fcas.core

import com.github.bhlangonijr.chesslib.Board
import com.github.bhlangonijr.chesslib.Side
import com.github.bhlangonijr.chesslib.Square
import com.github.bhlangonijr.chesslib.move.MoveList
import com.github.bhlangonijr.chesslib.pgn.PgnHolder

object ChessGame {
    const val START_FEN = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1"

    data class Record(val seed: String, val moves: List<String>) {
        fun positions(): List<String> {
            val start = ChessPosition.validate(seed)
            val board = Board().apply { loadFromFen(start) }
            return buildList {
                add(start)
                for (uci in moves) {
                    val move = board.legalMoves().firstOrNull { it.toString() == uci } ?: break
                    if (!board.doMove(move)) break
                    add(board.fen)
                }
            }
        }

        fun pgn(): String {
            val start = ChessPosition.validate(seed)
            val notation = san(start, moves)
            var number = start.substringAfterLast(' ').toInt()
            var white = whiteToMove(start)
            val movesWithNumbers = buildList {
                notation.forEachIndexed { index, move ->
                    if (white) add("$number.")
                    else if (index == 0) add("$number...")
                    add(move)
                    if (!white) number++
                    white = !white
                }
                add("*")
            }
            val headers = buildList {
                add("[Event \"F.C.A.S.\"]")
                add("[Site \"?\"]")
                add("[Date \"????.??.??\"]")
                add("[Round \"?\"]")
                add("[White \"?\"]")
                add("[Black \"?\"]")
                add("[Result \"*\"]")
                if (start != START_FEN) {
                    add("[SetUp \"1\"]")
                    add("[FEN \"$start\"]")
                }
            }
            return headers.joinToString("\n") + "\n\n" + movesWithNumbers.joinToString(" ") + "\n"
        }
    }

    data class Imported(val title: String, val record: Record)

    fun importPgn(text: String): List<Imported> {
        require(text.isNotBlank()) { "PGN kosong." }
        val parser = PgnHolder().apply { loadPgn(text.trimStart('\uFEFF')) }
        val games = parser.games.mapNotNull { game ->
            val halfMoves = game.halfMoves ?: return@mapNotNull null
            val seed = ChessPosition.validate(halfMoves.startFen ?: START_FEN)
            val moves = halfMoves.map { it.toString() }
            val white = game.whitePlayer?.name?.take(50) ?: "Putih"
            val black = game.blackPlayer?.name?.take(50) ?: "Hitam"
            Imported("$white – $black", Record(seed, moves))
        }
        require(games.isNotEmpty()) { "Belum ada partai catur standar yang dapat dibaca dari PGN." }
        return games
    }

    fun san(fen: String, moves: List<String>): List<String> {
        if (moves.isEmpty()) return emptyList()
        return runCatching {
            MoveList(fen).apply { loadFromText(moves.joinToString(" ")) }.toSanArray().toList()
        }.getOrElse { moves }
    }

    fun whiteToMove(fen: String) = fen.substringAfter(' ', "").startsWith("w ")

    fun movesFrom(fen: String, square: Int): List<String> {
        require(square in 0..63)
        val from = "${'a' + square % 8}${8 - square / 8}"
        val board = Board().apply { loadFromFen(ChessPosition.validate(fen)) }
        return board.legalMoves().map { it.toString() }.filter { it.startsWith(from) }
    }

    fun material(pieces: String): Int = pieces.sumOf { piece ->
        val value = when (piece.lowercaseChar()) {
            'p' -> 1
            'n', 'b' -> 3
            'r' -> 5
            'q' -> 9
            else -> 0
        }
        if (piece.isUpperCase()) value else -value
    }

    enum class Control { NONE, WHITE, BLACK, BOTH }

    data class Metrics(val control: List<Control>, val attackedPieces: Set<Int>, val checkedKing: Int?)

    fun metrics(fen: String): Metrics? {
        val fields = fen.trim().split(Regex("\\s+"))
        if (fields.size != 6) return null
        val knownTurn = fields[1] != "?"
        val candidates = if (knownTurn) listOf(fen) else listOf(fen.replace(" ? ", " w "), fen.replace(" ? ", " b "))
        val validated = candidates.firstNotNullOfOrNull { runCatching { ChessPosition.validate(it) }.getOrNull() }
            ?: return null
        val board = Board().apply { loadFromFen(validated) }
        val pieces = ChessPosition.decode(fields[0])
        val attacked = mutableSetOf<Int>()
        val control = List(64) { index ->
            val square = Square.squareAt((7 - index / 8) * 8 + index % 8)
            val white = board.squareAttackedBy(square, Side.WHITE) != 0L
            val black = board.squareAttackedBy(square, Side.BLACK) != 0L
            val piece = pieces[index]
            if (piece != '.' && if (piece.isUpperCase()) black else white) attacked.add(index)
            when {
                white && black -> Control.BOTH
                white -> Control.WHITE
                black -> Control.BLACK
                else -> Control.NONE
            }
        }
        val king = if (board.isKingAttacked) pieces.indexOf(if (whiteToMove(validated)) 'K' else 'k') else null
        return Metrics(control, attacked, king)
    }
}
