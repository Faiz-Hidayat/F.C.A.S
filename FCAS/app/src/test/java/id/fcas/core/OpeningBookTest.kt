package id.fcas.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class OpeningBookTest {
    private val keys = PolyglotKeys(File("src/main/assets/polyglot-keys.txt").readLines())

    @Test
    fun matchesCanonicalPolyglotKeysAndIgnoresUncapturableEp() {
        assertEquals("463b96181691fc9c", java.lang.Long.toUnsignedString(keys.hash(ChessGame.START_FEN), 16))
        val position = "rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b KQkq e3 0 1"
        assertEquals("823c9b50fd114196", java.lang.Long.toUnsignedString(keys.hash(position), 16))
        assertEquals(keys.hash(position), keys.hash(position.replace("e3", "-")))
    }

    @Test
    fun readsWeightedBookAndFiltersInvalidMoves() = withBook(".bin") { file ->
        val key = keys.hash(ChessGame.START_FEN)
        java.io.DataOutputStream(file.outputStream().buffered()).use {
            it.writeLong(key)
            it.writeShort(12 * 64 + 28)
            it.writeShort(30)
            it.writeInt(0)
            it.writeLong(key)
            it.writeShort(11 * 64 + 27)
            it.writeShort(10)
            it.writeInt(0)
            it.writeLong(key)
            it.writeShort(8)
            it.writeShort(80)
            it.writeInt(0)
        }
        val book = OpeningBook.Polyglot(file, keys)
        book.validateOrder()
        val moves = book.lookup(ChessGame.START_FEN, 5)
        assertEquals(listOf("e4", "d4"), moves.map { it.san })
        assertEquals(.75f, moves.first().share, .00001f)
    }

    @Test
    fun findsTheImportedBlackReplyAfterTheFirstWhiteMove() = withBook(".bin") { file ->
        val opening = ChessGame.Record(ChessGame.START_FEN, listOf("e2e4")).positions().last()
        java.io.DataOutputStream(file.outputStream()).use {
            it.writeLong(keys.hash(opening))
            it.writeShort(52 * 64 + 36)
            it.writeShort(100)
            it.writeInt(0)
        }
        val book = OpeningBook.Polyglot(file, keys)
        assertEquals("e7e5", book.lookup(opening, 1).single().uci)
        assertTrue(book.lookup(opening.replace("KQkq", "-"), 1).isEmpty())
    }

    @Test
    fun readsSanAndUciFromAnnotatedEpd() = withBook(".epd") { file ->
        val prefix = ChessGame.START_FEN.substringBeforeLast(" 0 1")
        file.writeText("$prefix id \"opening; test\"; bm e4 d2d4; pv Nf3 d5;\n")
        val moves = OpeningBook.Epd(file).lookup(ChessGame.START_FEN, 5)
        assertEquals(listOf("e2e4", "d2d4"), moves.map { it.uci })
        assertTrue(moves.all { it.share == .5f })
    }

    @Test
    fun normalizesPolyglotCastlingCoordinates() = withBook(".bin") { file ->
        val fen = "r3k2r/8/8/8/8/8/8/R3K2R w KQkq - 0 1"
        java.io.DataOutputStream(file.outputStream().buffered()).use {
            it.writeLong(keys.hash(fen))
            it.writeShort(4 * 64 + 7)
            it.writeShort(1)
            it.writeInt(0)
        }
        assertEquals("O-O", OpeningBook.Polyglot(file, keys).lookup(fen, 1).single().san)
    }

    @Test
    fun bundledOpeningBookOffersLegalInitialChoices() {
        val book = OpeningBook.Epd(File("src/main/assets/builtin-openings.epd"))
        val moves = book.lookup(ChessGame.START_FEN, 32).map { it.uci }
        assertTrue(moves.containsAll(listOf("e2e4", "d2d4", "g1f3")))
    }

    private fun withBook(extension: String, test: (File) -> Unit) {
        val file = File.createTempFile("fcas-opening", extension)
        try { test(file) } finally { file.delete() }
    }
}
