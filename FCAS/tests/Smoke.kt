package id.fcas.tests

import id.fcas.core.BoardVision
import id.fcas.core.BoardLocator
import id.fcas.core.ChessGame
import id.fcas.core.ChessPosition
import id.fcas.core.StockfishEngine
import id.fcas.core.PositionTracker
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.ceil

private const val START = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR"
private const val POSITION = "r1bqkbnr/pppp1ppp/2n5/4p3/4P3/5N2/PPPP1PPP/RNBQKB1R"
private const val POSITION_FEN = "$POSITION w KQkq - 2 3"

fun main(args: Array<String>) {
    val assets = File(args[0])
    val verifier = BoardVision.generic(File(assets, "acas-model/model.bin").readBytes())
    val start = pixels(File(assets, "demo-start.png"))
    val position = pixels(File(assets, "demo-position.png"))
    val reader = BoardVision.calibrate(start, true)
    check(ChessPosition.placement(reader.read(start, true).pieces) == START)
    check(ChessPosition.placement(reader.read(position, true).pieces) == POSITION)
    val invertedStart = flipSquares(start)
    val invertedPosition = flipSquares(position)
    val invertedReader = BoardVision.calibrate(invertedStart, false)
    check(ChessPosition.placement(invertedReader.read(invertedPosition, false).pieces) == POSITION)
    check(BoardLocator.find(start, BoardVision.SIDE, BoardVision.SIDE) == BoardLocator.Bounds(0, 0, BoardVision.SIDE))
    check(BoardVision.recognizeStartingPosition(start) { verifier }?.whiteAtBottom == true)
    check(BoardVision.recognizeStartingPosition(invertedStart) { verifier }?.whiteAtBottom == false)
    check(BoardVision.recognizeStartingPosition(position) { verifier } == null)
    check(ChessPosition.placement(reader.read(invertedPosition, false).pieces) == POSITION)
    check(runCatching { BoardVision.calibrate(position, true) }.isFailure)
    println("Vision: posisi awal, posisi dengan sorotan, orientasi terbalik dan penolakan kalibrasi lulus.")

    val stream = reader.streaming(true)
    check(stream.read(start).reclassified == 64)
    val changed = stream.read(position)
    check(changed.reclassified in 1..10)
    val steady = stream.read(position)
    check(steady.reclassified == 0 && steady.reading == changed.reading)
    val tracker = PositionTracker("rnbqkbnr/pppp1ppp/8/4p3/4P3/5N2/PPPP1PPP/RNBQKB1R b KQkq - 1 2")
    check(tracker.observe(changed.reading, 1).status == PositionTracker.Status.WAITING)
    check(tracker.observe(steady.reading, 2).move == "b8c6")
    println("Vision live: ${changed.reclassified} petak dibaca ulang. Frame identik: ${steady.reclassified}. Tracker: b8c6.")

    check(ChessPosition.validate(POSITION_FEN) == POSITION_FEN)
    val ep = "rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b KQkq e3 0 1"
    check(ChessPosition.validate(ep) == ep)
    val whiteEp = "rnbqkbnr/pppp1ppp/8/4p3/4P3/8/PPPP1PPP/RNBQKBNR w KQkq e6 0 2"
    check(ChessPosition.validate(whiteEp) == whiteEp)
    check(runCatching { ChessPosition.validate("$POSITION ? - - 0 1") }.isFailure)
    check(runCatching { ChessPosition.validate("$POSITION_FEN\ngo infinite") }.isFailure)
    check(runCatching { ChessPosition.validate(ep.replace("e3", "e6")) }.isFailure)
    check(runCatching { ChessPosition.validate("4k3/8/8/8/8/8/8/4K3 w K - 0 1") }.isFailure)
    check(runCatching { ChessPosition.validate("8/8/8/4k3/4K3/8/8/8 w - - 0 1") }.isFailure)
    println("FEN: pergantian giliran, hak rokade, en passant, dan posisi rusak lulus.")

    repeat(30) { reader.read(position, true) }
    val times = List(200) {
        val startNanos = System.nanoTime()
        check(reader.read(position, true).pieces == ChessPosition.decode(POSITION))
        (System.nanoTime() - startNanos) / 1_000_000.0
    }.sorted()
    fun percentile(fraction: Double) = times[ceil(fraction * times.size).toInt() - 1]
    println("Vision JVM host, ${times.size} bacaan: p50 %.3f ms, p95 %.3f ms".format(percentile(.50), percentile(.95)))

    if (args.size > 1) {
        StockfishEngine(File(args[1])).use { engine ->
            val first = engine.analyze(POSITION_FEN, 250)
            val second = engine.analyze(whiteEp, 250)
            val multi = engine.analyze(ChessGame.START_FEN, StockfishEngine.Options(timeMs = 800, multiPv = 3))
            val stalemate = engine.analyze("7k/5Q2/6K1/8/8/8/8/8 b - - 0 1", 250)
            val matePosition = "7k/5Q2/6K1/8/8/8/8/8 w - - 0 1"
            val mate = engine.analyze(matePosition, 250)
            val selected = engine.analyze(matePosition, StockfishEngine.Options(timeMs = 250), onlyMoves = listOf("g6f6"))
            check(first.bestMove != null && first.depth != null && first.startupMs != null)
            check(second.bestMove != null && second.depth != null && second.startupMs == null)
            check(multi.lines.size == 3 && multi.bestLine?.rank == 1 && multi.startupMs == null)
            check(multi.lines.map { it.depth }.distinct().size == 1)
            check(multi.lines.map { it.pv.first() }.distinct().size == 3)
            check(multi.lines.all { it.san.isNotEmpty() && it.san.first() != it.pv.first() })
            check(stalemate.bestMove == null)
            check(mate.positionScore == StockfishEngine.Score(1, true))
            check(selected.positionScore == null && selected.moveScore == StockfishEngine.Score(0, false))
            println("MultiPV: ${multi.lines.joinToString(" / ") { it.san.take(3).joinToString(" ") }}")
            println("Stockfish host: cold ${first.startupMs} ms, bestmove ${first.bestMove} / ${first.searchMs} ms, berikutnya ${second.bestMove} / ${second.searchMs} ms, stalemate lulus.")
            println("Mat dalam satu pada posisi penuh dan pat pada langkah g6f6 tersaji sebagai evaluasi berbeda.")
        }
    }
}

private fun pixels(file: File): IntArray {
    val image = ImageIO.read(file)
    val side = BoardVision.SIDE
    check(image.width == side && image.height == side)
    return image.getRGB(0, 0, side, side, null, 0, side)
}

private fun flipSquares(pixels: IntArray): IntArray {
    val side = BoardVision.SIDE
    val tile = side / 8
    return IntArray(pixels.size) { at ->
        val x = at % side
        val y = at / side
        val fromX = (7 - x / tile) * tile + x % tile
        val fromY = (7 - y / tile) * tile + y % tile
        pixels[fromY * side + fromX]
    }
}
