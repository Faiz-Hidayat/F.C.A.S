package id.fcas.core

import com.github.bhlangonijr.chesslib.Board
import com.github.bhlangonijr.chesslib.move.MoveList
import java.io.DataInputStream
import java.io.BufferedReader
import java.io.File
import java.io.RandomAccessFile

internal data class BookMove(val uci: String, val san: String, val weight: Long, val share: Float)

internal sealed class OpeningBook {
    abstract fun moves(fen: String): Map<String, Long>

    fun lookup(fen: String, limit: Int): List<BookMove> {
        val valid = runCatching { ChessPosition.validate(fen) }.getOrNull() ?: return emptyList()
        val weights = moves(valid)
        if (weights.isEmpty()) return emptyList()
        val legal = Board().apply { loadFromFen(valid) }.legalMoves().mapTo(HashSet()) { it.toString() }
        val usable = weights.filterKeys { it in legal }
        val total = usable.values.sum().coerceAtLeast(1)
        return usable.entries.sortedByDescending { it.value }.take(limit).map { (move, weight) ->
            BookMove(move, ChessGame.san(valid, listOf(move)).first(), weight, weight.toFloat() / total)
        }
    }

    internal class Polyglot(private val file: File, private val keys: PolyglotKeys) : OpeningBook() {
        init {
            require(file.length() >= RECORD_SIZE && file.length() % RECORD_SIZE == 0L) {
                "Buku Polyglot harus berisi rekaman biner 16 byte."
            }
        }

        fun validateOrder() = DataInputStream(file.inputStream().buffered(64 * 1024)).use { input ->
            var previous: Long? = null
            val records = file.length() / RECORD_SIZE
            for (index in 0 until records) {
                val key = input.readLong()
                require(previous == null || java.lang.Long.compareUnsigned(previous, key) <= 0) {
                    "Urutan indeks buku Polyglot tidak valid."
                }
                previous = key
                input.readLong()
            }
        }

        override fun moves(fen: String): Map<String, Long> = RandomAccessFile(file, "r").use { input ->
            val hash = keys.hash(fen)
            val records = input.length() / RECORD_SIZE
            var low = 0L
            var high = records
            while (low < high) {
                val middle = (low + high) / 2
                input.seek(middle * RECORD_SIZE)
                if (java.lang.Long.compareUnsigned(input.readLong(), hash) < 0) low = middle + 1 else high = middle
            }
            input.seek(low * RECORD_SIZE)
            val pieces = ChessPosition.decode(fen.substringBefore(' '))
            val result = linkedMapOf<String, Long>()
            for (index in low until records) {
                if (input.readLong() != hash) break
                val encoded = input.readUnsignedShort()
                val weight = input.readUnsignedShort().toLong()
                input.readInt() // Polyglot's learn field
                if (weight == 0L) continue
                val move = decodeMove(encoded, pieces) ?: continue
                result[move] = (result[move] ?: 0L) + weight
            }
            result
        }

        private fun decodeMove(encoded: Int, pieces: String): String? {
            fun square(bits: Int) = "${'a' + (bits and 7)}${1 + (bits shr 3 and 7)}"
            val from = square(encoded shr 6)
            var to = square(encoded)
            val promotion = encoded shr 12
            if (promotion !in 0..4 || from == to) return null
            val piece = pieces[checkNotNull(ChessPosition.square(from))]
            if (piece.lowercaseChar() == 'k' && from[0] == 'e' && from[1] == to[1]) {
                if (to[0] == 'h') to = "g${to[1]}"
                if (to[0] == 'a') to = "c${to[1]}"
            }
            return from + to + if (promotion == 0) "" else "nbrq"[promotion - 1]
        }

        companion object { private const val RECORD_SIZE = 16L }
    }

    internal class Epd(reader: BufferedReader) : OpeningBook() {
        constructor(file: File) : this(file.bufferedReader())
        private val positions = mutableMapOf<String, MutableSet<String>>()

        init {
            reader.useLines { lines ->
                lines.forEachIndexed { index, source ->
                    val line = source.trim().removePrefix("\uFEFF")
                    if (line.isEmpty() || line.startsWith('#') || line.startsWith(';')) return@forEachIndexed
                    val match = EPD.matchEntire(line)
                        ?: throw IllegalArgumentException("Format EPD tidak valid di baris ${index + 1}.")
                    val head = match.groupValues.subList(1, 5).joinToString(" ")
                    val fen = runCatching { ChessPosition.validate("$head 0 1") }.getOrElse {
                        throw IllegalArgumentException("Papan EPD tidak valid di baris ${index + 1}.")
                    }
                    val tail = match.groupValues[5].replaceFirst(FEN_CLOCKS, "")
                    val ops = operations(tail, index + 1)
                    val moves = ops["bm"] ?: ops["pm"]?.take(1) ?: ops["pv"]?.take(1) ?: emptyList()
                    if (moves.isNotEmpty()) positions.getOrPut(positionKey(fen), ::linkedSetOf).addAll(moves)
                }
            }
            require(positions.isNotEmpty()) { "Buku EPD perlu memuat anotasi langkah bm, pm, atau pv." }
        }

        override fun moves(fen: String): Map<String, Long> {
            val tokens = positions[positionKey(fen)] ?: return emptyMap()
            return tokens.mapNotNull { token ->
                if (UCI.matches(token)) token.lowercase()
                else runCatching {
                    MoveList(fen).apply { addSanMove(token.replace('0', 'O'), true, true) }.first().toString()
                }.getOrNull()
            }.associateWith { 1L }
        }

        private fun operations(text: String, line: Int): Map<String, List<String>> {
            val fields = mutableListOf<String>()
            var quoted = false
            var escaped = false
            var start = 0
            for ((index, char) in text.withIndex()) {
                if (escaped) {
                    escaped = false
                } else if (quoted && char == '\\') {
                    escaped = true
                } else if (char == '"') {
                    quoted = !quoted
                } else if (char == ';' && !quoted) {
                    fields.add(text.substring(start, index))
                    start = index + 1
                }
            }
            require(!quoted) { "Tanda kutip EPD belum lengkap di baris $line." }
            fields.add(text.substring(start))
            return fields.mapNotNull { field ->
                val words = field.trim().split(SPACE)
                words.firstOrNull()?.takeIf { words.size > 1 && it in setOf("bm", "pv", "pm") }
                    ?.let { it to words.drop(1) }
            }.toMap()
        }

        private fun positionKey(fen: String): String {
            val fields = fen.split(' ').take(4).toMutableList()
            if (PolyglotKeys.epFile(ChessPosition.decode(fields[0]), fields[1], fields[3]) == null) fields[3] = "-"
            return fields.joinToString(" ")
        }

        companion object {
            private val EPD = Regex("^(\\S+)\\s+([wb])\\s+(\\S+)\\s+(\\S+)(?:\\s+(.*))?$")
            private val FEN_CLOCKS = Regex("^\\d+\\s+\\d+(?:\\s+|$)")
            private val SPACE = Regex("\\s+")
            private val UCI = Regex("[a-h][1-8][a-h][1-8][qrbn]?", RegexOption.IGNORE_CASE)
        }
    }
}

/** Polyglot uses an unsigned 64-bit XOR hash, with a1 at index 0. */
internal class PolyglotKeys(values: List<String>) {
    private val random = values.map { java.lang.Long.parseUnsignedLong(it, 16) }.toLongArray()
    init { require(random.size == 781) }

    fun hash(fen: String): Long {
        val fields = fen.split(' ')
        val pieces = ChessPosition.decode(fields[0])
        var key = 0L
        for ((index, piece) in pieces.withIndex()) {
            if (piece == '.') continue
            val square = (7 - index / 8) * 8 + index % 8
            key = key xor random["pPnNbBrRqQkK".indexOf(piece) * 64 + square]
        }
        "KQkq".forEachIndexed { index, right ->
            if (right in fields[2]) key = key xor random[768 + index]
        }
        epFile(pieces, fields[1], fields[3])?.let { key = key xor random[772 + it] }
        if (fields[1] == "w") key = key xor random[780]
        return key
    }

    companion object {
        fun epFile(pieces: String, turn: String, ep: String): Int? {
            val square = ChessPosition.square(ep) ?: return null
            val pawn = if (turn == "w") 'P' else 'p'
            val file = square % 8
            val row = square / 8 + if (turn == "w") 1 else -1
            if (row !in 0..7) return null
            return file.takeIf {
                (file > 0 && pieces[row * 8 + file - 1] == pawn) ||
                    (file < 7 && pieces[row * 8 + file + 1] == pawn)
            }
        }
    }
}
