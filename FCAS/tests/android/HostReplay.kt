package id.fcas.tests

import com.github.bhlangonijr.chesslib.Board
import id.fcas.core.BoardLocator
import id.fcas.core.BoardVision
import id.fcas.core.OpeningBook
import id.fcas.core.PositionContext
import id.fcas.core.PositionTracker
import id.fcas.core.StockfishEngine
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs

fun main(args: Array<String>) {
    require(args.size in 3..5) { "Expected positions.tsv, Stockfish, model, orientation, and optional skipped plies" }
    val table = File(args[0])
    val vision = BoardVision.generic(File(args[2]).readBytes())
    val whiteAtBottom = when (args.getOrNull(3)) {
        null, "black" -> false
        "white" -> true
        else -> error("Orientation must be white or black")
    }
    val reader = vision.streaming(whiteAtBottom)
    val skipped = args.getOrNull(4)?.split(',')?.map(String::toInt)?.toSet().orEmpty()
    require(skipped.all { it > 1 }) { "The opening image is required to establish orientation" }
    val expectedMoves = mutableListOf<String>()
    var tracker: PositionTracker? = null
    StockfishEngine(File(args[1])).use { engine ->
        table.useLines { rows ->
            rows.forEachIndexed { index, row ->
                val (name, fen, move) = row.split('\t')
                expectedMoves += move
                if (index + 1 in skipped) {
                    println("SKIP source frame ${index + 1}: $move")
                    return@forEachIndexed
                }
                val image = ImageIO.read(table.resolveSibling(name))
                val rgb = image.getRGB(0, 0, image.width, image.height, null, 0, image.width)
                val region = checkNotNull(BoardLocator.find(rgb, image.width, image.height))
                val side = BoardVision.SIDE
                val pixels = IntArray(side * side) { offset ->
                    val x = region.left + (2 * (offset % side) + 1) * region.size / (2 * side)
                    val y = region.top + (2 * (offset / side) + 1) * region.size / (2 * side)
                    rgb[y * image.width + x]
                }
                val backgrounds = { BoardVision.backgroundColors(pixels, whiteAtBottom) }
                val raw = reader.read(pixels).reading
                val verified = reader.verify(pixels, raw, raw.reviewSquares.toList(), resample = true)
                val current = tracker ?: run {
                    val source = vision.verifySource(pixels, vision.read(pixels, true), true, true)
                    check(source.whiteAtBottom == whiteAtBottom)
                    val record = checkNotNull(PositionContext.firstMove(source.reading, backgrounds()))
                    PositionTracker(record.positions().last(), record).also { tracker = it }
                }
                if (index > 0) {
                    val now = index * 1000L
                    current.observe(verified, index.toLong(), now, backgrounds)
                    current.settle(index.toLong(), now + PositionTracker.RESYNC_MS, backgrounds)
                    reader.rememberVerified(current.pieces, verified)
                }
                check(current.fen == fen) { "Ply ${index + 1}: expected $fen, got ${current.fen}" }
                check(current.record.moves == expectedMoves) { "Ply ${index + 1}: unexpected move history" }
                val search = engine.analyze(fen, StockfishEngine.Options(timeMs = 50), current.record)
                val legal = Board().apply { loadFromFen(fen) }.legalMoves().map { it.toString() }
                check(if (legal.isEmpty()) search.bestMove == null else search.bestMove in legal)
                if (index == 0 && move == "e2e4") {
                    val score = checkNotNull(search.positionScore)
                    check(!score.mate && abs(score.amount) < 125) { "Unexpected opening score ${score.label()}" }
                    println("PASS first move evaluation (Black to move): ${score.label()}")
                    val epd = "rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b KQkq - bm e7e5;"
                    val book = epd.reader().buffered().use { OpeningBook.Epd(it) }
                    check(book.lookup(current.fen, 1).single().uci == "e7e5")
                    println("PASS imported EPD position lookup: ...e5")
                }
                println("PASS ply ${index + 1}: $move, ${search.bestMove}, $fen")
            }
        }
    }
}
