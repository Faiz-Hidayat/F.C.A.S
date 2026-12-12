package id.fcas.core

import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** A single engine's UCI stream. Send and receive are serialized by the analysis worker. */
internal abstract class UciChannel : AutoCloseable {
    private val output = LinkedBlockingQueue<String>()
    @Volatile private var failure: String? = null

    abstract fun send(command: String)

    fun emit(message: String) {
        message.lineSequence().map(String::trim).filter(String::isNotEmpty).forEach { output.offer(it) }
    }

    fun fail(message: String) {
        failure = message
        output.offer("")
    }

    fun await(
        timeoutMs: Long,
        onPoll: (() -> Unit)? = null,
        timeoutMessage: String = "Engine tidak merespons tepat waktu.",
        accept: (String) -> Boolean
    ) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (true) {
            failure?.let { throw IOException(it) }
            onPoll?.invoke()
            val remaining = deadline - System.nanoTime()
            if (remaining <= 0) throw IOException(timeoutMessage)
            val line = output.poll(minOf(remaining, 40_000_000L), TimeUnit.NANOSECONDS) ?: continue
            if (line.startsWith("info string ERROR", ignoreCase = true)) throw IOException(line.removePrefix("info string "))
            if (accept(line)) return
        }
    }
}

internal object UciAnalysis {
    private val movePattern = Regex("[a-h][1-8][a-h][1-8][qrbn]?")

    internal fun positionCommand(fen: String, history: ChessGame.Record?): String =
        if (history != null && history.moves.isNotEmpty() && history.moves.all(movePattern::matches)) {
            "position fen ${ChessPosition.validate(history.seed)} moves ${history.moves.joinToString(" ")}"
        } else "position fen $fen"

    fun analyze(
        engine: UciChannel,
        fen: String,
        options: StockfishEngine.Options,
        startupMs: Long?,
        timeoutMs: Long,
        history: ChessGame.Record?,
        onlyMoves: List<String>,
        superseded: () -> Boolean
    ): StockfishEngine.Search {
        if (superseded()) throw CancellationException()
        require(onlyMoves.all(movePattern::matches))
        val start = System.nanoTime()
        val iterations = mutableListOf<List<StockfishEngine.Line>>()
        val frame = mutableListOf<StockfishEngine.Line>()
        var bestMove: String? = null
        var diagnostic: String? = null
        var rootScore: StockfishEngine.Score? = null
        // The caller only supplies a record whose final position is this FEN.
        val position = positionCommand(fen, history)
        val command = buildString {
            append("go movetime ${options.timeMs}")
            options.depthLimit?.let { append(" depth $it") }
            if (onlyMoves.isNotEmpty()) append(" searchmoves ${onlyMoves.joinToString(" ")}")
        }
        engine.send(position)
        engine.send(command)
        var stopDeadline: Long? = null
        engine.await(timeoutMs, onPoll = {
            if (superseded()) {
                val deadline = stopDeadline
                if (deadline == null) {
                    engine.send("stop")
                    stopDeadline = System.nanoTime() + 1_500_000_000
                } else if (System.nanoTime() >= deadline) {
                    throw IOException("Engine tidak menuntaskan pencarian yang dibatalkan.")
                }
            }
        }) { line ->
            when {
                line.startsWith("bestmove ") -> {
                    bestMove = line.substringAfter(' ').substringBefore(' ').takeIf(movePattern::matches)
                    true
                }
                line.startsWith("info string Fusion: ") -> {
                    diagnostic = line.removePrefix("info string Fusion: ")
                    false
                }
                else -> {
                    parse(line)?.let { (variation, root) ->
                        if (root != null) rootScore = root
                        if (variation != null && variation.rank <= options.multiPv) {
                            val previous = frame.lastOrNull()
                            if (previous != null && (previous.depth != variation.depth || previous.rank >= variation.rank)) {
                                iterations.add(frame.toList())
                                frame.clear()
                            }
                            frame.add(variation)
                        }
                    }
                    false
                }
            }
        }
        if (superseded()) throw CancellationException()
        val policyTimedOut = bestMove == null && diagnostic?.startsWith("error: Maia wait limit reached") == true
        if (bestMove == null && !policyTimedOut &&
            com.github.bhlangonijr.chesslib.Board().apply { loadFromFen(fen) }.legalMoves().isNotEmpty()) {
            throw IOException(diagnostic ?: "Engine tidak mengembalikan langkah untuk posisi ini.")
        }
        // An engine can stop partway through its deepest MultiPV iteration.
        // Prefer the largest coherent set that still contains its final best move.
        val iteration = (iterations + listOf(frame)).asReversed()
            .filter { group -> group.any { it.pv.firstOrNull() == bestMove } }
            .map { group -> group.distinctBy { it.pv.firstOrNull() } }
            .maxByOrNull { it.size }.orEmpty()
        val lines = iteration.sortedWith(compareBy({ it.pv.firstOrNull() != bestMove }, { it.rank }))
            .mapIndexed { index, line -> line.copy(rank = index + 1, san = ChessGame.san(fen, line.pv)) }
        return StockfishEngine.Search(bestMove, lines, startupMs, elapsed(start), diagnostic, rootScore,
            restricted = onlyMoves.isNotEmpty(), policyTimedOut = policyTimedOut)
    }

    private fun parse(line: String): Pair<StockfishEngine.Line?, StockfishEngine.Score?>? {
        if (!line.startsWith("info depth ")) return null
        val tokens = line.split(' ')
        val depth = tokens.getOrNull(2)?.toIntOrNull() ?: return null
        val pvAt = tokens.indexOf("pv")
        val pv = if (pvAt >= 0) tokens.drop(pvAt + 1).takeWhile(movePattern::matches) else emptyList()
        val rankAt = tokens.indexOf("multipv")
        val rank = if (rankAt >= 0) tokens.getOrNull(rankAt + 1)?.toIntOrNull() ?: return null else 1
        val scoreAt = tokens.indexOf("score")
        if (scoreAt < 0 || "upperbound" in tokens || "lowerbound" in tokens) return null
        val amount = tokens.getOrNull(scoreAt + 2)?.toIntOrNull() ?: return null
        val score = when (tokens.getOrNull(scoreAt + 1)) {
            "cp" -> StockfishEngine.Score(amount, false)
            "mate" -> StockfishEngine.Score(amount, true)
            else -> return null
        }
        val probability = tokens.indexOf("prob").takeIf { it >= 0 }
            ?.let { tokens.getOrNull(it + 1)?.toFloatOrNull() }?.takeIf { it in 0f..100f }
        val root = listOf("rootcp" to false, "rootmate" to true).firstNotNullOfOrNull { (name, mate) ->
            val at = tokens.indexOf(name)
            if (at < 0) null else tokens.getOrNull(at + 1)?.toIntOrNull()?.let { StockfishEngine.Score(it, mate) }
        }
        val variation = if (pv.isNotEmpty() || depth == 0) StockfishEngine.Line(rank, depth, score, pv, probability = probability) else null
        return variation to root
    }

    fun elapsed(start: Long): Long = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
}
