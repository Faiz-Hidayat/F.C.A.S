package id.fcas.core

import java.io.File
import java.io.IOException

/** Fixed local executable with a serialized UCI input and a dedicated output reader. */
internal class StockfishProcess(executable: File, onLine: (String) -> Unit, onExit: (String) -> Unit) : AutoCloseable {
    private val process = run {
        if (!executable.canExecute()) throw IOException("Biner Stockfish untuk perangkat ini tidak tersedia.")
        ProcessBuilder(executable.absolutePath).redirectErrorStream(true).start()
    }
    private val input = process.outputStream.bufferedWriter()
    val isAlive get() = process.isAlive

    init {
        Thread({
            try {
                process.inputStream.bufferedReader().useLines { it.forEach(onLine) }
            } catch (_: IOException) {
                // The output consumer handles the process exit below.
            } finally {
                onExit("Proses Stockfish berhenti sebelum hasil diterima.")
            }
        }, "fcas-stockfish-output").apply { isDaemon = true }.start()
    }

    fun send(command: String) {
        input.write(command)
        input.newLine()
        input.flush()
    }

    override fun close() {
        process.destroyForcibly()
    }
}
