package id.fcas.core

import java.io.File
import java.util.Locale
import java.util.concurrent.CancellationException
import kotlin.math.tanh

/** Keeps one local UCI process ready. The caller serializes searches. */
class StockfishEngine(private val executable: File) : AutoCloseable {
    data class Options(
        val timeMs: Int = 250,
        val multiPv: Int = 1,
        val threads: Int = 1,
        val hashMb: Int = 16,
        val elo: Int? = null,
        val skill: Int = 20,
        val depthLimit: Int? = null
    ) {
        init {
            require(timeMs in 50..5000 && multiPv in 1..5 && threads in 1..4 && hashMb in 16..128)
            require(elo == null || elo in 1320..3190)
            require(skill in 0..20 && (depthLimit == null || depthLimit in 1..30))
        }
    }

    data class Score(val amount: Int, val mate: Boolean) {
        fun label(): String = if (mate) "M$amount" else String.format(Locale.US, "%+.2f", amount / 100.0)

        fun whiteLabel(whiteToMove: Boolean): String = perspectiveLabel(whiteToMove, true)

        fun perspectiveLabel(whiteToMove: Boolean, asWhite: Boolean): String {
            if (mate && amount == 0) return if (whiteToMove) "Hitam menang" else "Putih menang"
            return if (whiteToMove == asWhite) label() else copy(amount = -amount).label()
        }

        /** Visual scale centered at equality, from White's perspective. */
        fun whiteShare(whiteToMove: Boolean): Float {
            val movingSide = if (mate) {
                if (amount > 0) 1f else 0f
            } else {
                (0.5 + 0.5 * tanh(amount / 400.0)).toFloat()
            }
            return if (whiteToMove) movingSide else 1f - movingSide
        }
    }

    data class Line(
        val rank: Int,
        val depth: Int,
        val evaluation: Score,
        val pv: List<String>,
        val san: List<String> = pv,
        val probability: Float? = null
    )

    data class Search(
        val bestMove: String?,
        val lines: List<Line>,
        val startupMs: Long?,
        val searchMs: Long,
        val diagnostic: String? = null,
        val rootScore: Score? = null,
        val restricted: Boolean = false,
        val policyTimedOut: Boolean = false
    ) {
        val bestLine get() = lines.firstOrNull()?.takeIf { it.pv.firstOrNull() == bestMove }
        val depth get() = bestLine?.depth
        val score get() = bestLine?.evaluation?.label()
        val pv get() = bestLine?.pv.orEmpty()
        val positionScore get() = if (restricted) null else rootScore ?: bestLine?.evaluation
        val moveScore get() = bestLine?.evaluation
    }

    private class Connection(executable: File) : UciChannel() {
        val process = StockfishProcess(executable, ::emit, ::fail)
        var options: Options? = null

        override fun send(command: String) = process.send(command)

        fun apply(next: Options) {
            val old = options
            var changed = false
            fun option(name: String, value: Any, previous: Any?) {
                if (value != previous) {
                    send("setoption name $name value $value")
                    changed = true
                }
            }
            option("Threads", next.threads, old?.threads)
            option("Hash", next.hashMb, old?.hashMb)
            option("MultiPV", next.multiPv, old?.multiPv)
            option("Skill Level", next.skill, old?.skill)
            option("UCI_LimitStrength", next.elo != null, old?.let { it.elo != null })
            next.elo?.let { option("UCI_Elo", it, old?.elo) }
            if (changed) {
                send("isready")
                await(if (old == null) 30_000 else 8_000,
                    timeoutMessage = "Stockfish 19: konfigurasi engine belum siap.") { it == "readyok" }
            }
            options = next
        }

        override fun close() {
            fail("Sesi Stockfish ditutup.")
            process.close()
        }
    }

    private val lock = Any()
    private var connection: Connection? = null
    private var closed = false

    fun analyze(position: String, moveTimeMs: Int): Search = analyze(position, Options(timeMs = moveTimeMs))

    fun analyze(
        position: String, options: Options, history: ChessGame.Record? = null, onlyMoves: List<String> = emptyList(),
        superseded: () -> Boolean = { false }
    ): Search {
        val fen = ChessPosition.validate(position)
        val launchedAt = System.nanoTime()
        val (engine, isNew) = synchronized(lock) {
            check(!closed) { "Sesi Stockfish sudah ditutup." }
            val current = connection
            if (current != null && current.process.isAlive) {
                current to false
            } else {
                Connection(executable).also { connection = it } to true
            }
        }
        try {
            if (isNew) {
                engine.send("uci")
                engine.await(30_000, timeoutMessage = "Stockfish 19: proses UCI belum siap.") { it == "uciok" }
            }
            engine.apply(options)
            val startupMs = if (isNew) UciAnalysis.elapsed(launchedAt) else null
            val searchGrace = if (isNew) 20_000L else 5_000L
            return UciAnalysis.analyze(engine, fen, options, startupMs, options.timeMs + searchGrace,
                history, onlyMoves, superseded)
        } catch (failure: Exception) {
            if (failure !is CancellationException) {
                synchronized(lock) {
                    if (connection === engine) connection = null
                    engine.close()
                }
            }
            throw failure
        }
    }

    override fun close() {
        synchronized(lock) {
            closed = true
            connection?.close()
            connection = null
        }
    }

}
