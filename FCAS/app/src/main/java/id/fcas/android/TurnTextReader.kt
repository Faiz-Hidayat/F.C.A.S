package id.fcas.android

import android.app.Application
import android.graphics.Bitmap
import android.util.AtomicFile
import com.googlecode.tesseract.android.TessBaseAPI
import id.fcas.core.PositionContext
import java.io.File
import kotlin.math.roundToInt

internal class TurnTextReader(private val app: Application) {
    private val directory = File(app.filesDir, "turn-ocr-4.1.0")

    fun read(image: Bitmap, board: BoardRegion): Char? {
        val top = (board.top - board.size * 7 / 10).coerceAtLeast(0)
        val bottom = board.top - 2
        if (bottom - top < 16) return null
        return runCatching {
            installData()
            val base = TessBaseAPI()
            try {
                if (!base.init(directory.absolutePath, "eng", TessBaseAPI.OEM_LSTM_ONLY)) return null
                base.setPageSegMode(TessBaseAPI.PageSegMode.PSM_SINGLE_BLOCK)
                val caption = caption(image, board.left, top, board.size, bottom - top)
                try {
                    base.setImage(caption)
                    PositionContext.parseLabel(base.getUTF8Text().orEmpty())
                } finally {
                    caption.recycle()
                }
            } finally {
                base.recycle()
            }
        }.getOrNull()
    }

    @Synchronized
    private fun installData() {
        val file = File(directory, "tessdata/eng.traineddata")
        if (file.length() == TRAINED_DATA_SIZE) return
        check(file.parentFile?.let { it.isDirectory || it.mkdirs() } == true)
        val atomic = AtomicFile(file)
        val output = atomic.startWrite()
        try {
            app.assets.open("tessdata/eng.traineddata").use { input ->
                check(input.copyTo(output) == TRAINED_DATA_SIZE)
            }
            atomic.finishWrite(output)
        } catch (error: Exception) {
            atomic.failWrite(output)
            throw error
        }
    }

    private fun caption(image: Bitmap, left: Int, top: Int, width: Int, height: Int): Bitmap {
        val pixels = IntArray(width * height)
        image.getPixels(pixels, 0, width, left, top, width, height)
        val histogram = IntArray(256)
        for (i in pixels.indices) {
            val c = pixels[i]
            val gray = (77 * (c ushr 16 and 255) + 150 * (c ushr 8 and 255) + 29 * (c and 255)) / 256
            pixels[i] = gray
            histogram[gray]++
        }
        fun cutoff(count: Int): Int {
            var sum = 0
            for (value in histogram.indices) {
                sum += histogram[value]
                if (sum > count) return value
            }
            return 255
        }
        val low = cutoff(pixels.size / 100)
        val high = cutoff(pixels.size * 99 / 100)
        val spread = (high - low).coerceAtLeast(1)
        for (i in pixels.indices) {
            val value = ((pixels[i] - low) * 255 / spread).coerceIn(0, 255)
            pixels[i] = 0xff000000.toInt() or (value * 0x010101)
        }
        val source = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
        if (width >= 960) return source
        val scale = minOf(4.0, 960.0 / width)
        val scaled = Bitmap.createScaledBitmap(source, (width * scale).roundToInt(), (height * scale).roundToInt(), true)
        source.recycle()
        return scaled
    }

    private companion object {
        const val TRAINED_DATA_SIZE = 4_113_088L
    }
}
