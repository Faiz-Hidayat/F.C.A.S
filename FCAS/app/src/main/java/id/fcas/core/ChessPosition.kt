package id.fcas.core

import kotlin.math.abs

/** Small FEN encoder and sanity checker for standard chess. */
object ChessPosition {
    private const val PIECES = "PNBRQKpnbrqk"
    private val whitespace = Regex("\\s+")
    private val knightOffsets = arrayOf(-2 to -1, -2 to 1, -1 to -2, -1 to 2, 1 to -2, 1 to 2, 2 to -1, 2 to 1)
    private val rayDirections = arrayOf(-1 to -1, -1 to 0, -1 to 1, 0 to -1, 0 to 1, 1 to -1, 1 to 0, 1 to 1)

    fun placement(pieces: String): String {
        require(pieces.length == 64 && pieces.all { it == '.' || it in PIECES })
        return pieces.chunked(8).joinToString("/") { rank ->
            buildString {
                var empty = 0
                for (piece in rank) {
                    if (piece == '.') {
                        empty++
                    } else {
                        if (empty > 0) append(empty)
                        empty = 0
                        append(piece)
                    }
                }
                if (empty > 0) append(empty)
            }
        }
    }

    fun decode(placement: String): String {
        val ranks = placement.split('/')
        require(ranks.size == 8) { "Susunan FEN harus memiliki delapan baris." }
        return ranks.joinToString("") { rank ->
            val squares = buildString {
                var previousWasDigit = false
                for (symbol in rank) {
                    require(symbol in PIECES || symbol in '1'..'8' && !previousWasDigit) {
                        "Susunan FEN mengandung simbol yang tidak valid."
                    }
                    if (symbol in '1'..'8') repeat(symbol.digitToInt()) { append('.') }
                    else append(symbol)
                    previousWasDigit = symbol in '1'..'8'
                }
            }
            require(squares.length == 8) { "Setiap baris FEN harus memiliki delapan petak." }
            squares
        }
    }

    fun square(name: String): Int? {
        if (name.length != 2 || name[0] !in 'a'..'h' || name[1] !in '1'..'8') return null
        return (8 - name[1].digitToInt()) * 8 + (name[0] - 'a')
    }

    fun validate(fen: String): String {
        require(fen.length <= 120 && '\n' !in fen && '\r' !in fen) { "Masukkan FEN dalam satu baris." }
        val fields = fen.trim().split(whitespace)
        require(fields.size == 6 && fields[1] in listOf("w", "b")) {
            "Isi keenam kolom FEN. Gunakan w atau b untuk giliran."
        }
        val board = decode(fields[0])
        require(board.count { it == 'K' } == 1 && board.count { it == 'k' } == 1) {
            "Periksa hasil bacaan. Papan harus berisi satu raja per warna."
        }
        require(board.count(Char::isUpperCase) <= 16 && board.count(Char::isLowerCase) <= 16 &&
            board.count { it == 'P' } <= 8 && board.count { it == 'p' } <= 8 &&
            (board.take(8) + board.takeLast(8)).none { it == 'P' || it == 'p' }
        ) { "Periksa jumlah bidak dan pion pada baris pertama atau kedelapan." }

        val whiteTurn = fields[1] == "w"
        require(!attacked(board, board.indexOf(if (whiteTurn) 'k' else 'K'), whiteTurn)) {
            "Periksa FEN. Raja dari pihak yang menunggu giliran berada dalam skak."
        }
        val castling = fields[2]
        require(castling == "-" || castling.isNotEmpty() && castling == "KQkq".filter { it in castling }) {
            "Hak rokade harus berurutan KQkq atau ditulis - jika tidak ada."
        }
        require(('K' !in castling || board[60] == 'K' && board[63] == 'R') &&
            ('Q' !in castling || board[60] == 'K' && board[56] == 'R') &&
            ('k' !in castling || board[4] == 'k' && board[7] == 'r') &&
            ('q' !in castling || board[4] == 'k' && board[0] == 'r')
        ) { "Hak rokade tidak sesuai dengan posisi raja dan benteng." }

        val halfmove = fields[4].toIntOrNull()
        val fullmove = fields[5].toIntOrNull()
        require(halfmove != null && halfmove in 0..9999 && fullmove != null && fullmove in 1..9999) {
            "Nomor halfmove harus 0–9999 dan fullmove harus 1–9999."
        }
        if (fields[3] != "-") {
            val target = square(fields[3])
            val expectedRank = if (whiteTurn) '6' else '3'
            val pawnOffset = if (whiteTurn) 8 else -8
            require(target != null && fields[3][1] == expectedRank && board[target] == '.' &&
                board[target + pawnOffset] == (if (whiteTurn) 'p' else 'P') && board[target - pawnOffset] == '.' &&
                halfmove == 0
            ) { "Target en passant tidak konsisten dengan papan dan giliran." }
        }
        return listOf(placement(board), fields[1], castling, fields[3], halfmove, fullmove).joinToString(" ")
    }

    private fun attacked(board: String, king: Int, byWhite: Boolean): Boolean {
        fun matching(piece: Char, kind: Char) = piece == if (byWhite) kind.uppercaseChar() else kind
        fun at(row: Int, file: Int): Char = if (row in 0..7 && file in 0..7) board[row * 8 + file] else '.'
        val row = king / 8
        val file = king % 8
        val pawnRow = row + if (byWhite) 1 else -1
        if (matching(at(pawnRow, file - 1), 'p') || matching(at(pawnRow, file + 1), 'p')) return true
        if (knightOffsets.any { (dr, df) -> matching(at(row + dr, file + df), 'n') }) return true
        for ((dr, df) in rayDirections) {
            val diagonal = abs(dr) + abs(df) == 2
            for (distance in 1..7) {
                val rank = row + dr * distance
                val col = file + df * distance
                if (rank !in 0..7 || col !in 0..7) break
                val piece = at(rank, col)
                if (piece == '.') continue
                if (matching(piece, 'q') || matching(piece, if (diagonal) 'b' else 'r') ||
                    distance == 1 && matching(piece, 'k')
                ) return true
                break
            }
        }
        return false
    }
}
