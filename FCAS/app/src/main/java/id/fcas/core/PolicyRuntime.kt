package id.fcas.core

import androidx.annotation.Keep
import org.json.JSONArray
import java.io.Closeable
import java.security.SecureRandom
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** One serialized QuickJS context for a bundled engine. */
@Keep
internal class PolicyRuntime(
    private val assets: (String) -> ByteArray,
    private val onRequest: (String, JSONArray) -> Unit,
    private val onError: (String) -> Unit
) : Closeable {
    private val executor = ScheduledThreadPoolExecutor(1) { task -> Thread(task, "fcas-policy") }.apply {
        removeOnCancelPolicy = true
        executeExistingDelayedTasksAfterShutdownPolicy = false
    }
    private val timers = mutableMapOf<Int, ScheduledFuture<*>>()
    private var handle = 0L
    @Volatile private var closed = false

    @Synchronized fun start() = submit {
        System.loadLibrary("fcas_policy")
        handle = nativeOpen()
        check(handle != 0L) { "Runtime JavaScript tidak dapat dibuat." }
        evaluate(assets("native-policy.js").decodeToString())
    }

    @Synchronized fun run(script: String) = submit { evaluate(script) }

    private fun submit(task: () -> Unit) {
        if (closed) return
        executor.execute {
            if (!closed) {
                try {
                    task()
                } catch (failure: Exception) {
                    onError(failure.message ?: "Runtime JavaScript berhenti.")
                } catch (failure: LinkageError) {
                    onError(failure.message ?: "Runtime JavaScript gagal dimuat.")
                }
            }
        }
    }

    private fun evaluate(script: String) {
        check(handle != 0L) { "Runtime JavaScript belum siap." }
        nativeEvaluate(handle, script)?.let(onError)
    }

    @Keep private fun readModule(path: String): ByteArray? = readAsset(path, ".js")

    @Keep private fun dispatch(operation: String, json: ByteArray): ByteArray? {
        if (closed) return null
        val arguments = JSONArray(json.decodeToString())
        return when (operation) {
            "asset" -> readAsset(arguments.getString(0), ".json")
            "clock" -> (System.nanoTime() / 1_000_000L).toString().encodeToByteArray()
            "random" -> random.nextInt().toString().encodeToByteArray()
            "schedule" -> {
                val id = arguments.getInt(0)
                val delay = arguments.optLong(1).coerceIn(0L, 120_000L)
                timers[id] = executor.schedule({
                    timers.remove(id)
                    if (!closed) evaluate("fcasRunTimer($id)")
                }, delay, TimeUnit.MILLISECONDS)
                null
            }
            "cancel" -> {
                timers.remove(arguments.getInt(0))?.cancel(false)
                null
            }
            else -> {
                onRequest(operation, arguments)
                null
            }
        }
    }

    private fun readAsset(path: String, suffix: String): ByteArray? {
        if (!safePath.matches(path) || !path.endsWith(suffix) ||
            path.split('/').any { it == "." || it == ".." || it.isEmpty() }) return null
        return assets(path)
    }

    @Synchronized override fun close() {
        if (closed) return
        closed = true
        executor.execute {
            if (handle != 0L) nativeClose(handle)
            handle = 0L
            timers.clear()
        }
        executor.shutdown()
    }

    private external fun nativeOpen(): Long
    private external fun nativeEvaluate(handle: Long, script: String): String?
    private external fun nativeClose(handle: Long)

    private companion object {
        val safePath = Regex("[A-Za-z0-9_./-]+")
        val random = SecureRandom()
    }
}
