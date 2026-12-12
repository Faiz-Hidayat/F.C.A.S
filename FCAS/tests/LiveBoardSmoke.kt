package id.fcas.tests

import id.fcas.core.BoardLocator
import id.fcas.core.BoardVision
import id.fcas.core.ChessGame
import id.fcas.core.ChessPosition
import id.fcas.core.PositionContext
import id.fcas.core.PositionTracker
import id.fcas.core.StockfishEngine
import id.fcas.core.UciAnalysis
import java.io.File
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.imageio.ImageIO

fun main(args: Array<String>) {
    val assets = File(args[0])
    val executable = File(args[1])
    val uciCommands = File(args[2])
    val screenshots = args.getOrNull(3)?.let(::File)
    val seed = ChessGame.START_FEN
    val line = listOf("e2e4", "c7c5", "g1f3", "d7d6", "d2d4", "c5d4")
    val expected = ChessGame.Record(seed, line)
    val positions = expected.positions()
    check(positions.size == line.size + 1)

    val startImage = BoardImage(screenshots?.resolve("start.png") ?: File(assets, "demo-start.png"))
    val first = startImage.sample()
    val verifier = BoardVision.generic(File(assets, "acas-model/model.bin").readBytes())
    val beforeFen = positions[5]
    val afterFen = positions[6]
    val before = screenshots?.resolve("before.png")?.let(::boardPixels) ?: render(first, beforeFen)
    val after = screenshots?.resolve("after.png")?.let(::boardPixels) ?: render(first, afterFen)
    val initialPosition = checkNotNull(BoardVision.recognizeStartingPosition(first) { verifier })
    val vision = initialPosition.vision
    val swapped = swapRoyalPieces(boardPixels(File(assets, "demo-start.png")))
    check(BoardVision.startingPattern(swapped) != null)
    check(BoardVision.recognizeStartingPosition(swapped) { verifier } == null)
    println("Susunan dengan raja dan ratu tertukar ditolak sebagai posisi awal standar.")
    val reader = vision.streaming(true)
    val tracker = PositionTracker(beforeFen, expected.copy(moves = line.dropLast(1)))
    check(tracker.observe(reader.read(before).reading, 1, 0).status == PositionTracker.Status.UNCHANGED)
    val threats = checkNotNull(ChessGame.metrics(beforeFen)).attackedPieces
    check(listOf("c5", "d4").all { ChessPosition.square(it) in threats })
    screenshots?.resolve("obstructed.png")?.takeIf(File::exists)?.let { input ->
        val alternate = PositionTracker(beforeFen)
        val pixels = boardPixels(input)
        val read = vision.read(pixels, true)
        val colors = { BoardVision.backgroundColors(pixels, true) }
        alternate.observe(read, 1, 0, colors)
        alternate.settle(1, PositionTracker.QUIET_MS, colors)
        alternate.settle(1, PositionTracker.RESYNC_MS, colors)
        check(alternate.fen == beforeFen)
        println("Papan tertutup panel tidak mengganti posisi terverifikasi.")
    }

    StockfishEngine(executable).use { engine ->
        val superseded = AtomicBoolean()
        val polls = AtomicInteger()
        val searching = CountDownLatch(1)
        val worker = Executors.newSingleThreadExecutor()
        try {
            val earlier = worker.submit<Boolean> {
                try {
                    engine.analyze(beforeFen, StockfishEngine.Options(timeMs = 4000), tracker.record, superseded = {
                        if (polls.incrementAndGet() >= 2) searching.countDown()
                        superseded.get()
                    })
                    false
                } catch (_: CancellationException) {
                    true
                }
            }
            check(searching.await(15, TimeUnit.SECONDS))
            val update = reader.read(after)
            val colors = { BoardVision.backgroundColors(after, true) }
            check(tracker.observe(update.reading, 2, 61, colors).status == PositionTracker.Status.WAITING)
            check(tracker.settle(2, 61 + PositionTracker.QUIET_MS - 1, colors) == null)
            val result = checkNotNull(tracker.settle(2, 61 + PositionTracker.QUIET_MS, colors))
            check(result.status == PositionTracker.Status.ACCEPTED && result.move == "c5d4" && result.fen == afterFen)
            check(ChessGame.san(checkNotNull(result.beforeLastMove), result.moves) == listOf("cxd4"))
            check(tracker.record == expected && tracker.record.positions().last() == afterFen)
            val cancelAt = System.nanoTime()
            superseded.set(true)
            check(earlier.get(2, TimeUnit.SECONDS))
            val cancelledMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - cancelAt)
            val latest = engine.analyze(afterFen, StockfishEngine.Options(timeMs = 250), tracker.record, listOf("f3d4"))
            check(latest.bestMove == "f3d4" && latest.positionScore == null && latest.moveScore != null)
            println("Vision → cxd4 → UCI: ${update.reclassified} tiles, stop ${cancelledMs} ms, latest ${latest.bestMove}.")
        } finally {
            worker.shutdownNow()
        }
    }

    val continuation = PositionTracker(beforeFen, expected.copy(moves = line.dropLast(1)))
    val replacementReader = vision.streaming(true)
    continuation.restartObservation()
    check(continuation.observe(replacementReader.read(after).reading, 2, 0).status == PositionTracker.Status.WAITING)
    check(continuation.settle(2, PositionTracker.QUIET_MS)?.move == "c5d4")
    continuation.restartObservation()
    check(continuation.observe(vision.streaming(true).read(after).reading, 2, 300).status == PositionTracker.Status.UNCHANGED)
    check(continuation.record == expected && continuation.fen == afterFen && continuation.earlierRecords.isEmpty())
    println("Baca ulang setelah cxd4 menyambung enam ply. Pratinjau identik mempertahankan FEN dan riwayat.")

    continuation.toggleHistorySync(waitForSourceMove = true)
    continuation.observe(vision.read(before, true), 3, 500)
    check(continuation.settle(3, 500 + PositionTracker.QUIET_MS)?.status == PositionTracker.Status.RESTORED)
    check(continuation.fen == beforeFen && continuation.record.moves.size == 5 && continuation.exportRecord == expected)
    continuation.observe(vision.read(after, true), 4, 700)
    check(continuation.settle(4, 700 + PositionTracker.QUIET_MS)?.move == "c5d4")
    check(continuation.record == expected && continuation.earlierRecords.isEmpty())
    println("Mundur ke FEN sebelumnya lalu maju lagi mempertahankan satu salinan enam ply.")

    val bounds = startImage.bounds
    val shifted = startImage.sample(if (screenshots == null) {
        bounds.copy(left = bounds.left + 2, top = bounds.top + 1, size = bounds.size - 3)
    } else bounds.copy(top = bounds.top - 2))
    val start = checkNotNull(BoardVision.recognizeStartingPosition(shifted) { verifier })
    val startReading = start.vision.read(shifted, start.whiteAtBottom)
    check(startReading.pieces == BoardVision.START)
    val freshFen = PositionContext.observe(BoardVision.Reading(BoardVision.START, emptySet()),
        BoardVision.backgroundColors(shifted, start.whiteAtBottom),
        shownTurn = null, previousFen = null, verifiedStart = true).fen
    check(freshFen == seed)
    val fresh = PositionTracker(freshFen)
    check(fresh.observe(startReading, 1, 0).status == PositionTracker.Status.UNCHANGED)
    check(fresh.record.moves.isEmpty() && fresh.earlierRecords.isEmpty())
    check(UciAnalysis.positionCommand(fresh.fen, fresh.record) == "position fen $seed")
    StockfishEngine(executable).use { newEngine ->
        val firstMove = newEngine.analyze(fresh.fen, StockfishEngine.Options(timeMs = 250), fresh.record, listOf("e2e4"))
        check(firstMove.startupMs != null && firstMove.bestMove == "e2e4")
    }
    println("Partai baru menerima crop sedikit bergeser, menyemai FEN awal lengkap, dan memulai engine serta riwayat baru.")

    val short = ChessGame.Record(seed, listOf("e2e4", "d7d5", "e4d5", "d8d5"))
    val jumped = render(first, short.positions().last())
    val catchingUp = PositionTracker(seed)
    val reading = vision.read(jumped, true)
    catchingUp.observe(reading, 1, 0)
    val started = System.nanoTime()
    check(catchingUp.settle(1, PositionTracker.QUIET_MS)?.moves == short.moves)
    println("Empat ply legal, urutan dan PGN tepat (${(System.nanoTime() - started) / 1_000_000.0} ms pencocokan host).")

    var confirmed = continuation.record
    if (screenshots != null) {
        val frame = BoardImage(screenshots.resolve("after.png"))
        val shifted = frame.bounds.copy(top = frame.bounds.top + 6)
        val adjusted = checkNotNull(BoardLocator.near(shifted, frame.width, frame.height, frame::color))
        val watching = PositionTracker(beforeFen, expected.copy(moves = line.dropLast(1)))
        val streaming = vision.streaming(true)
        val fallback = verifier.streaming(true)
        streaming.read(before)
        val pixels = frame.sample(shifted)
        val unclear = streaming.read(pixels).reading
        val verify = unclear.reviewSquares.filter { unclear.pieces[it] != watching.pieces[it] }
        val old = if (verify.size in 1..6) fallback.verify(pixels, unclear, verify) else unclear
        val missed = watching.observe(old, 10, 0)
        val beforeRetry = watching.settle(10, PositionTracker.QUIET_MS)
        check(beforeRetry?.status != PositionTracker.Status.ACCEPTED && missed.status != PositionTracker.Status.UNCHANGED)
        watching.restartObservation()
        streaming.invalidate()
        watching.observe(streaming.read(frame.sample(adjusted)).reading, 10, 200)
        val recoveredCrop = watching.settle(10, 200 + PositionTracker.QUIET_MS)
        check(recoveredCrop?.move == "c5d4" && recoveredCrop.fen == afterFen && watching.record == expected)
        confirmed = watching.record
        StockfishEngine(executable).use { engine ->
            val suggestion = engine.analyze(checkNotNull(recoveredCrop.fen), StockfishEngine.Options(timeMs = 250), confirmed, listOf("f3d4"))
            check(suggestion.bestMove == "f3d4")
        }
        println("Crop bergeser 6 px: ${beforeRetry?.status ?: missed.status} → ${recoveredCrop.status}, cxd4 diterima.")

        val gap = PositionTracker(seed)
        val target = vision.read(after, true)
        val backgrounds = { BoardVision.backgroundColors(after, true) }
        gap.observe(target, 1, 0, backgrounds)
        check(gap.settle(1, PositionTracker.QUIET_MS, backgrounds)?.status == PositionTracker.Status.UNMATCHED)
        val recovered = checkNotNull(gap.settle(1, PositionTracker.RESYNC_MS, backgrounds))
        check(recovered.status == PositionTracker.Status.RESYNCED && recovered.fen == afterFen.substringBefore(' ') + " w - - 0 1")
        check(gap.record.moves.isEmpty())
        println("Lompatan enam ply: FEN terbaru dipulihkan dari sorotan c5/d4, riwayat baru kosong.")
    }

    uciCommands.writeText(
        UciAnalysis.positionCommand(beforeFen, expected.copy(moves = line.dropLast(1))) + "\n" +
            UciAnalysis.positionCommand(afterFen, confirmed) + "\nf3d4\n"
    )
}

private fun boardPixels(path: File) = BoardImage(path).sample()

private class BoardImage(path: File) {
    private val image = ImageIO.read(path)
    val width: Int = image.width
    val height: Int = image.height
    private val pixels = image.getRGB(0, 0, width, height, null, 0, width)
    val bounds = checkNotNull(BoardLocator.find(pixels, width, height))

    fun color(x: Int, y: Int) = pixels[y * width + x]

    fun sample(region: BoardLocator.Bounds = bounds): IntArray {
        val side = BoardVision.SIDE
        return IntArray(side * side) { index ->
            val x = region.left + (2 * (index % side) + 1) * region.size / (2 * side)
            val y = region.top + (2 * (index / side) + 1) * region.size / (2 * side)
            color(x, y)
        }
    }
}

private fun swapRoyalPieces(source: IntArray): IntArray {
    val side = BoardVision.SIDE
    val tile = side / 8
    val result = source.copyOf()
    for (rank in listOf(0, 7)) for (file in listOf(3, 4)) {
        val y = rank * tile
        val from = (7 - file) * tile
        val to = file * tile
        val before = source[(y + 2) * side + from + 2]
        val after = source[(y + 2) * side + to + 2]
        for (row in 0 until tile) for (col in 0 until tile) {
            val color = source[(y + row) * side + from + col]
            result[(y + row) * side + to + col] = if (color == before) after else color
        }
    }
    return result
}

private fun render(theme: IntArray, fen: String): IntArray {
    val after = ChessPosition.decode(fen.substringBefore(' '))
    val side = BoardVision.SIDE
    val tile = side / 8
    return IntArray(theme.size) { index ->
        val x = index % side
        val y = index / side
        val square = y / tile * 8 + x / tile
        val piece = after[square]
        val parity = (square / 8 + square % 8) % 2
        val match = BoardVision.START.indices.firstOrNull {
            BoardVision.START[it] == piece && (it / 8 + it % 8) % 2 == parity
        } ?: BoardVision.START.indexOf(piece)
        theme[(match / 8 * tile + y % tile) * side + match % 8 * tile + x % tile]
    }
}
