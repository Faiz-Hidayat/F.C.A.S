package id.fcas.tests

import com.github.bhlangonijr.chesslib.Board
import id.fcas.core.ChessGame
import id.fcas.core.MaiaInference
import id.fcas.core.PolicyRuntime
import id.fcas.core.StockfishEngine
import id.fcas.core.StockfishProcess
import id.fcas.core.UciAnalysis
import id.fcas.core.UciChannel
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.channels.FileChannel
import java.util.Base64
import java.util.concurrent.CancellationException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

private class TestPolicy(
    kind: String, assets: File, private val stockfish: File, private val model: MaiaInference
) : UciChannel() {
    private val inference = Executors.newSingleThreadExecutor()
    private val decoder = Base64.getDecoder()
    private val encoder = Base64.getEncoder()
    private val active = ConcurrentHashMap<Pair<Int, Int>, MaiaInference.Cancellation>()
    val requested = AtomicInteger()
    val cancelled = AtomicInteger()
    private var process: StockfishProcess? = null
    @Volatile private var stopping = false
    @Volatile var inferenceDelayMs = 0L
    private val runtime = PolicyRuntime({ assets.resolve(it).readBytes() }, ::request, ::fail)

    init {
        try {
            runtime.start()
            await(20_000) { it == "host ready" }
            runtime.run("window.fcasEngine.start(${JSONObject.quote(kind)}, true)")
            send("uci")
            await(25_000) { it == "uciok" }
            send("setoption name MultiPV value 3")
            send("isready")
            await(30_000) { it == "readyok" }
        } catch (failure: Exception) {
            close()
            throw failure
        }
    }

    private fun request(operation: String, args: JSONArray) {
        when (operation) {
            "ready" -> emit("host ready")
            "line" -> emit(args.getString(0))
            "error" -> fail(args.getString(0))
            "maiaStart" -> runtime.run("window.fcasEngine.maiaReady(${args.getInt(0)},${model.channels})")
            "maiaInfer" -> {
                val port = args.getInt(0)
                val id = args.getInt(1)
                val key = port to id
                val cancellation = MaiaInference.Cancellation()
                val delay = inferenceDelayMs
                active[key] = cancellation
                requested.incrementAndGet()
                inference.execute {
                    try {
                        if (delay > 0) Thread.sleep(delay)
                        val result = model.run(args.getInt(2), decoder.decode(args.getString(3)),
                            decoder.decode(args.getString(4)), decoder.decode(args.getString(5)), cancellation)
                        val moves = JSONObject.quote(encoder.encodeToString(result.moves))
                        val values = JSONObject.quote(encoder.encodeToString(result.values))
                        runtime.run("window.fcasEngine.maiaResult($port,$id,$moves,$values)")
                    } catch (error: Exception) {
                        val message = JSONObject.quote(error.message ?: "Maia inference failed")
                        if (!stopping) runtime.run("window.fcasEngine.maiaError($port,$id,$message)")
                    } finally {
                        active.remove(key)
                    }
                }
            }
            "maiaCancel" -> for ((key, cancellation) in active) {
                if (key.first == args.getInt(0)) {
                    cancellation.cancel()
                    cancelled.incrementAndGet()
                }
            }
            "stockfish" -> {
                val engine = process ?: StockfishProcess(stockfish, { line ->
                    runtime.run("window.fcasEngine.stockfishLine(${JSONObject.quote(line)})")
                }, { error -> if (!stopping) fail(error) }).also { process = it }
                engine.send(args.getString(0))
            }
            else -> error("Unexpected bridge operation: $operation")
        }
    }

    override fun send(command: String) = runtime.run("window.fcasEngine.send(${JSONObject.quote(command)})")
    fun waitForInference() = inference.submit {}.get(10, TimeUnit.SECONDS)

    override fun close() {
        stopping = true
        active.values.forEach(MaiaInference.Cancellation::cancel)
        runtime.close()
        inference.shutdown()
        inference.awaitTermination(15, TimeUnit.SECONDS)
        process?.close()
    }
}

private fun verifyActiveCancellation() {
    val job = Executors.newSingleThreadExecutor()
    try {
        val cancellation = MaiaInference.Cancellation()
        val entered = CountDownLatch(1)
        val released = CountDownLatch(1)
        val result = job.submit<Boolean> {
            val error = runCatching {
                cancellation.run {
                    entered.countDown()
                    check(released.await(5, TimeUnit.SECONDS))
                }
            }.exceptionOrNull()
            error is CancellationException
        }
        check(entered.await(5, TimeUnit.SECONDS))
        cancellation.cancel()
        released.countDown()
        check(result.get(5, TimeUnit.SECONDS))
        println("PASS active native RunOptions can be terminated and released")
    } finally {
        job.shutdownNow()
    }
}

fun main(args: Array<String>) {
    val assets = File(args[0])
    val executable = File(args[1])
    val modelFile = args.getOrNull(2)?.let(::File) ?: assets.resolve("app/assets/engines/Maia3/model/maia3_simplified.onnx")
    val afterE4 = "rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b KQkq e3 0 1"
    val afterD4 = "rnbqkbnr/pppppppp/8/8/3P4/8/PPP1PPPP/RNBQKBNR b KQkq d3 0 1"
    val castled = "r1bq1rk1/pppp1ppp/2n2n2/2b1p3/2B1P3/3P1N2/PPP2PPP/RNBQ1RK1 w - - 3 6"
    val options = StockfishEngine.Options(timeMs = 400, multiPv = 3, hashMb = 16)
    val bytes = modelFile.inputStream().use { it.channel.map(FileChannel.MapMode.READ_ONLY, 0, modelFile.length()) }
    val legal = Board().apply { loadFromFen(castled) }.legalMoves().map { it.toString() }
    MaiaInference(bytes).use { model ->
        verifyActiveCancellation()
        for (kind in listOf("maia", "fusion", "maia", "fusion")) {
            TestPolicy(kind, assets, executable, model).use { engine ->
                val opening = UciAnalysis.analyze(engine, afterE4, options, null, 20_000, null, listOf("e7e5")) { false }
                check(opening.bestMove == "e7e5") { "$kind: unexpected searchmoves result ${opening.bestMove}" }
                val midgame = UciAnalysis.analyze(engine, castled, options, null, 20_000, null, emptyList()) { false }
                check(midgame.bestMove in legal) { "$kind did not return a legal move: ${midgame.bestMove}" }
                println("PASS $kind: e7e5 from Black, ${midgame.bestMove} after both castles")
                if (kind == "fusion") {
                    engine.inferenceDelayMs = 2_500
                    val late = UciAnalysis.analyze(engine, afterD4, options, null, 10_000, null, emptyList()) { false }
                    check(late.policyTimedOut && late.bestMove == null)
                    engine.inferenceDelayMs = 0
                    engine.waitForInference()
                    val next = UciAnalysis.analyze(engine, castled, options, null, 10_000, null, emptyList()) { false }
                    check(next.bestMove in legal)
                    println("PASS fusion: Maia deadline and subsequent search in the same session")
                }
                engine.inferenceDelayMs = 500
                val before = engine.requested.get()
                val previousCancellations = engine.cancelled.get()
                val stopped = runCatching {
                    UciAnalysis.analyze(engine, ChessGame.START_FEN, options, null, 10_000, null, emptyList()) {
                        engine.requested.get() > before
                    }
                }.exceptionOrNull()
                check(stopped is CancellationException)
                engine.inferenceDelayMs = 0
                engine.waitForInference()
                check(engine.cancelled.get() > previousCancellations)
                val next = UciAnalysis.analyze(engine, castled, options, null, 10_000, null, emptyList()) { false }
                check(next.bestMove in legal)
                println("PASS $kind: native cancellation and reuse")
            }
        }
    }
}
