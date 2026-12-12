package id.fcas.core

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CancellationException

/** Executes the same bundled Maia model through ONNX Runtime's native CPU provider. */
internal class MaiaInference private constructor(open: (OrtEnvironment, OrtSession.SessionOptions) -> OrtSession) :
    AutoCloseable {
    constructor(model: File) : this({ environment, options -> environment.createSession(model.absolutePath, options) })
    constructor(model: ByteBuffer) : this({ environment, options -> environment.createSession(model, options) })

    data class Output(val moves: ByteArray, val values: ByteArray)

    class Cancellation {
        @Volatile private var cancelled = false
        private var active: OrtSession.RunOptions? = null

        @Synchronized fun cancel() {
            if (cancelled) return
            cancelled = true
            active?.setTerminate(true)
        }

        fun check() {
            if (cancelled) throw CancellationException("Inferensi Maia dibatalkan.")
        }

        fun <T> run(block: (OrtSession.RunOptions) -> T): T = OrtSession.RunOptions().use { options ->
            synchronized(this) {
                check()
                active = options
            }
            try {
                block(options).also { check() }
            } finally {
                synchronized(this) { active = null }
            }
        }
    }

    private val environment = OrtEnvironment.getEnvironment()
    private val session = OrtSession.SessionOptions().use { options ->
        options.setIntraOpNumThreads(2)
        options.setInterOpNumThreads(1)
        open(environment, options)
    }
    val channels: Int

    init {
        try {
            val input = session.inputInfo["tokens"]?.info as? TensorInfo
            require(input?.type == OnnxJavaType.FLOAT && input.shape.size == 3 && input.shape[1] == 64L &&
                input.shape[2] in listOf(12L, 96L) && session.inputNames.containsAll(listOf("elo_self", "elo_oppo")) &&
                session.outputNames.containsAll(listOf("logits_move", "logits_value"))) {
                "Bentuk model Maia 3 tidak sesuai."
            }
            channels = input.shape[2].toInt()
        } catch (failure: Exception) {
            session.close()
            throw failure
        }
    }

    fun run(batch: Int, tokens: ByteArray, self: ByteArray, opponent: ByteArray,
        cancellation: Cancellation = Cancellation()): Output {
        require(batch > 0 && tokens.size.toLong() == batch.toLong() * 64 * channels * Float.SIZE_BYTES &&
            self.size.toLong() == batch.toLong() * Float.SIZE_BYTES && opponent.size == self.size) {
            "Input Maia 3 tidak sesuai dengan model."
        }
        val batchShape = longArrayOf(batch.toLong())
        tensor(tokens, longArrayOf(batch.toLong(), 64, channels.toLong())).use { board ->
            tensor(self, batchShape).use { player ->
                tensor(opponent, batchShape).use { rival ->
                    return cancellation.run { options ->
                        session.run(mapOf("tokens" to board, "elo_self" to player, "elo_oppo" to rival), options)
                            .use { outputs ->
                                Output(bytes(outputs, "logits_move", batch * 4352), bytes(outputs, "logits_value", batch * 3))
                            }
                    }
                }
            }
        }
    }

    private fun tensor(bytes: ByteArray, shape: LongArray): OnnxTensor =
        OnnxTensor.createTensor(environment, ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer(), shape)

    private fun bytes(result: OrtSession.Result, name: String, count: Int): ByteArray {
        val output = (result.get(name).orElseThrow() as OnnxTensor).floatBuffer
        check(output.remaining() == count) { "Keluaran Maia 3 tidak lengkap." }
        val data = ByteBuffer.allocate(count * Float.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        data.asFloatBuffer().put(output)
        return data.array()
    }

    override fun close() = session.close()
}
