package id.fcas.android

import android.content.Context
import android.util.Base64
import android.util.Log
import id.fcas.core.ChessGame
import id.fcas.core.ChessPosition
import id.fcas.core.MaiaInference
import id.fcas.core.PolicyRuntime
import id.fcas.core.StockfishEngine
import id.fcas.core.StockfishProcess
import id.fcas.core.UciAnalysis
import id.fcas.core.UciChannel
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.channels.FileChannel
import java.util.concurrent.CancellationException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

internal enum class EngineChoice(val label: String, val workerId: String? = null) {
    STOCKFISH("Stockfish 19"),
    MAIA("Maia 3", "maia"),
    FUSION("Fusion", "fusion")
}

/** Runs the bundled policy modules with the native chess and neural engines. */
internal class AcasEngine(context: Context, val kind: EngineChoice) : UciChannel() {
    data class Options(
        val search: StockfishEngine.Options,
        val elo: Int,
        val opponentElo: Int,
        val personality: String,
        val stockfishWeight: Int,
        val learning: Boolean
    )

    private val app = context.applicationContext
    private val executable = File(context.applicationInfo.nativeLibraryDir, "libfcas_stockfish.so")
    private val stockfishIo = if (kind == EngineChoice.FUSION) Executors.newSingleThreadExecutor() else null
    @Volatile private var stockfish: StockfishProcess? = null
    private val maiaIo = Executors.newSingleThreadExecutor { task -> Thread(task, "fcas-maia-native") }
    private var maia: MaiaInference? = null
    private val maiaRequests = ConcurrentHashMap<Pair<Int, Int>, MaiaInference.Cancellation>()
    @Volatile private var closed = false
    private var initialized = false
    private var lastOptions: Options? = null

    private val runtime = PolicyRuntime(
        assets = { path -> app.assets.open("acas-engines/$path").use { it.readBytes() } },
        onRequest = ::routePolicy,
        onError = { message -> if (!closed) fail("${kind.label}: ${message.take(300)}") }
    )

    init {
        requireNotNull(kind.workerId)
        runtime.start()
    }

    private fun routePolicy(operation: String, args: JSONArray) {
        when (operation) {
            "ready" -> emit(HOST_READY)
            "line" -> emit(args.getString(0))
            "error" -> fail("${kind.label}: ${args.getString(0).take(300)}")
            "stockfish" -> routeStockfish(args.getString(0))
            "maiaStart" -> {
                val port = args.getInt(0)
                routeMaia(port, -1) { model -> "window.fcasEngine.maiaReady($port,${model.channels})" }
            }
            "maiaInfer" -> {
                val port = args.getInt(0)
                val id = args.getInt(1)
                val batch = args.getInt(2)
                val tokens = args.getString(3)
                val self = args.getString(4)
                val opponent = args.getString(5)
                val request = MaiaInference.Cancellation()
                routeMaia(port, id, request) { model ->
                    require(batch in 1..64 && tokens.length <= 2_097_152 && self.length <= 512 && opponent.length <= 512)
                    val result = model.run(batch, Base64.decode(tokens, Base64.NO_WRAP),
                        Base64.decode(self, Base64.NO_WRAP), Base64.decode(opponent, Base64.NO_WRAP), request)
                    val moves = Base64.encodeToString(result.moves, Base64.NO_WRAP)
                    val values = Base64.encodeToString(result.values, Base64.NO_WRAP)
                    "window.fcasEngine.maiaResult($port,$id,${JSONObject.quote(moves)},${JSONObject.quote(values)})"
                }
            }
            "maiaCancel" -> cancelMaia(args.getInt(0))
            else -> error("Operasi runtime tidak dikenal.")
        }
    }

    private fun routeMaia(port: Int, id: Int, request: MaiaInference.Cancellation? = null,
        reply: (MaiaInference) -> String) {
        if (closed) return
        val key = port to id
        if (request != null) maiaRequests[key] = request
        try {
            maiaIo.execute {
                val script = try {
                    if (closed) return@execute
                    request?.check()
                    val model = maia ?: openMaia().also { maia = it }
                    reply(model)
                } catch (error: Exception) {
                    maiaError(port, id, error)
                } catch (error: LinkageError) {
                    maiaError(port, id, error)
                } finally {
                    if (request != null) maiaRequests.remove(key, request)
                }
                if (!closed) runCatching { js(script) }
            }
        } catch (_: RejectedExecutionException) {
            if (request != null) maiaRequests.remove(key, request)
        }
    }

    private fun cancelMaia(port: Int? = null) {
        for ((key, request) in maiaRequests) {
            if (port == null || key.first == port) {
                runCatching { request.cancel() }.onFailure {
                    Log.w("FcasEngine", "Permintaan penghentian Maia gagal dikirim.", it)
                }
            }
        }
    }

    private fun maiaError(port: Int, id: Int, error: Throwable): String {
        val message = "Maia 3 native: ${error.message?.take(220) ?: "model gagal dijalankan"}"
        return "window.fcasEngine.maiaError($port,$id,${JSONObject.quote(message)})"
    }

    private fun openMaia(): MaiaInference {
        val began = System.nanoTime()
        val precision = if (BuildConfig.MAIA_FP32) "FP32" else "FP16"
        Log.i("FcasEngine", "${kind.label}: membuka model Maia $precision dari APK")
        return app.assets.openFd(MAIA_MODEL_ASSET).use { asset ->
            check(asset.length > 0L) { "Aset model Maia 3 tidak lengkap." }
            asset.createInputStream().use { input ->
                val model = input.channel.map(FileChannel.MapMode.READ_ONLY, asset.startOffset, asset.length)
                MaiaInference(model).also {
                    Log.i("FcasEngine", "${kind.label}: model Maia siap dalam ${UciAnalysis.elapsed(began)} ms")
                }
            }
        }
    }

    private fun routeStockfish(command: String) {
        val worker = stockfishIo ?: return
        if (closed || command.length > 65_536 || '\n' in command || '\r' in command ||
            command.substringBefore(' ') !in STOCKFISH_COMMANDS) return
        try {
            worker.execute {
                if (closed) return@execute
                try {
                    val process = stockfish ?: StockfishProcess(executable, onLine = { line ->
                        if (!closed) runCatching { js("window.fcasEngine.stockfishLine(${JSONObject.quote(line)})") }
                    }, onExit = { message -> if (!closed) fail("Fusion: $message") }).also { stockfish = it }
                    if (closed) process.close()
                    else process.send(command)
                } catch (failure: IOException) {
                    if (!closed) fail("Fusion: ${failure.message ?: "Stockfish tidak dapat dimulai."}")
                }
            }
        } catch (_: RejectedExecutionException) {
            // A queued runtime message can arrive just after its session closes.
        }
    }

    fun analyze(
        position: String, options: Options, history: ChessGame.Record?, onlyMoves: List<String>, superseded: () -> Boolean
    ): StockfishEngine.Search {
        val fen = ChessPosition.validate(position)
        val launched = System.nanoTime()
        val cold = !initialized
        if (cold) {
            await(30_000, timeoutMessage = "${kind.label}: runtime JavaScript belum siap.") { it == HOST_READY }
            js("window.fcasEngine.start(${JSONObject.quote(kind.workerId)}, true)")
            send("uci")
            await(65_000, timeoutMessage = "${kind.label}: inisialisasi UCI melewati batas waktu.") { it == "uciok" }
        }
        if (lastOptions != options) {
            send("setoption name MultiPV value ${options.search.multiPv}")
            send("setoption name UCI_Elo value ${options.elo}")
            send("setoption name Enemy_Elo value ${options.opponentElo}")
            send("setoption name ACAS_LearningMode value ${options.learning}")
            if (kind == EngineChoice.FUSION) {
                send("setoption name Personality value ${options.personality}")
                send("setoption name Stockfish Weight value ${options.stockfishWeight}")
                send("setoption name Hash value ${options.search.hashMb}")
            }
            send("isready")
            await(if (cold) 65_000 else 15_000,
                timeoutMessage = "${kind.label}: model belum siap dianalisis.") { it == "readyok" }
            lastOptions = options
        }
        initialized = true
        if (superseded()) throw CancellationException()
        try {
            return UciAnalysis.analyze(this, fen, options.search, if (cold) UciAnalysis.elapsed(launched) else null,
                options.search.timeMs + 24_000L, history, onlyMoves, superseded)
        } finally {
            cancelMaia()
        }
    }

    override fun send(command: String) = js("window.fcasEngine.send(${JSONObject.quote(command)})")

    private fun js(script: String) {
        if (closed) throw IOException("Sesi ${kind.label} ditutup.")
        runtime.run(script)
    }

    @Synchronized override fun close() {
        if (closed) return
        closed = true
        fail("Sesi ${kind.label} ditutup.")
        cancelMaia()
        stockfishIo?.shutdownNow()
        stockfish?.close()
        maiaIo.execute {
            runCatching { maia?.close() }
            maia = null
        }
        maiaIo.shutdown()
        runtime.close()
    }

    companion object {
        private const val HOST_READY = "fcas host ready"
        private const val MAIA_MODEL_ASSET = "acas-engines/app/assets/engines/Maia3/model/maia3_simplified.onnx"
        private val STOCKFISH_COMMANDS = setOf("uci", "isready", "setoption", "ucinewgame", "position", "go", "stop", "ponderhit", "quit")
    }
}
