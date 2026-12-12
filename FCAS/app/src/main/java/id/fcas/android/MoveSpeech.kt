package id.fcas.android

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import java.util.Locale

internal class MoveSpeech(private val context: Context) {
    private val main = Handler(Looper.getMainLooper())
    private var engine: TextToSpeech? = null
    private var ready = false
    private var indonesian = false
    private var pending: Pair<String, Float>? = null
    private var generation = 0

    fun say(move: String, rate: Float) {
        pending = move to rate
        if (engine == null) {
            val id = ++generation
            engine = TextToSpeech(context) { status ->
                main.post {
                    if (id == generation) {
                        if (status == TextToSpeech.SUCCESS) {
                            engine?.let {
                                indonesian = it.setLanguage(Locale.forLanguageTag("id-ID")) >= 0
                                ready = indonesian || it.setLanguage(Locale.US) >= 0
                            }
                            play()
                        }
                    }
                }
            }
        } else play()
    }

    fun stop() {
        pending = null
        engine?.stop()
    }

    fun release() {
        generation++
        stop()
        engine?.shutdown()
        ready = false
        engine = null
    }

    private fun play() {
        if (!ready) return
        val (move, rate) = pending ?: return
        pending = null
        val join = if (indonesian) " ke " else " to "
        val promotion = when (move.getOrNull(4)) {
            'q' -> if (indonesian) "ratu" else "queen"
            'r' -> if (indonesian) "benteng" else "rook"
            'b' -> if (indonesian) "gajah" else "bishop"
            'n' -> if (indonesian) "kuda" else "knight"
            else -> null
        }
        val suffix = promotion?.let { ", $it" }.orEmpty()
        val text = move.take(2).toList().joinToString(" ") + join +
            move.drop(2).take(2).toList().joinToString(" ") + suffix
        engine?.setSpeechRate(rate)
        engine?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "fcas-$move")
    }
}
