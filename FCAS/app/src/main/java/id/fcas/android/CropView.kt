package id.fcas.android

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import id.fcas.core.BoardLocator
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sign

class CropView(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val viewport = RectF()
    private val bounds = RectF()
    private var bitmap: Bitmap? = null
    private var anchorX = 0f
    private var anchorY = 0f
    var onRegion: (BoardRegion) -> Unit = {}

    init { contentDescription = "Area gambar. Tarik dari satu sudut papan ke sudut seberang." }

    fun show(frame: Bitmap, region: BoardRegion) {
        if (bitmap === frame && region() == region) return
        bitmap = frame
        bounds.set(region.left.toFloat(), region.top.toFloat(),
            (region.left + region.size).toFloat(), (region.top + region.size).toFloat())
        fit()
        invalidate()
    }

    private fun region(): BoardRegion {
        val source = requireNotNull(bitmap) { "Buka gambar papan terlebih dahulu." }
        val x = bounds.left.roundToInt().coerceIn(0, source.width - 1)
        val y = bounds.top.roundToInt().coerceIn(0, source.height - 1)
        val size = minOf(bounds.width().roundToInt(), source.width - x, source.height - y)
        return BoardRegion(x, y, size)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = fit()

    private fun fit() {
        val frame = bitmap ?: return
        val scale = minOf(width.toFloat() / frame.width, height.toFloat() / frame.height)
        val w = frame.width * scale
        val h = frame.height * scale
        viewport.set((width - w) / 2, (height - h) / 2, (width + w) / 2, (height + h) / 2)
    }

    override fun onDraw(canvas: Canvas) {
        val frame = bitmap ?: return
        canvas.drawColor(Color.rgb(25, 34, 28))
        paint.color = Color.WHITE
        canvas.drawBitmap(frame, null, viewport, paint)
        val scale = viewport.width() / frame.width
        val box = RectF(
            viewport.left + bounds.left * scale, viewport.top + bounds.top * scale,
            viewport.left + bounds.right * scale, viewport.top + bounds.bottom * scale
        )
        paint.color = Color.argb(115, 10, 15, 10)
        canvas.drawRect(viewport.left, viewport.top, viewport.right, box.top, paint)
        canvas.drawRect(viewport.left, box.bottom, viewport.right, viewport.bottom, paint)
        canvas.drawRect(viewport.left, box.top, box.left, box.bottom, paint)
        canvas.drawRect(box.right, box.top, viewport.right, box.bottom, paint)
        paint.color = Color.rgb(200, 237, 130)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2 * resources.displayMetrics.density
        canvas.drawRect(box, paint)
        paint.style = Paint.Style.FILL
        val radius = 3 * resources.displayMetrics.density
        canvas.drawCircle(box.left, box.top, radius, paint)
        canvas.drawCircle(box.right, box.top, radius, paint)
        canvas.drawCircle(box.left, box.bottom, radius, paint)
        canvas.drawCircle(box.right, box.bottom, radius, paint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val frame = bitmap ?: return false
        if (viewport.isEmpty) return false
        val scale = viewport.width() / frame.width
        val x = ((event.x - viewport.left) / scale).coerceIn(0f, frame.width.toFloat())
        val y = ((event.y - viewport.top) / scale).coerceIn(0f, frame.height.toFloat())
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!viewport.contains(event.x, event.y)) return false
                parent.requestDisallowInterceptTouchEvent(true)
                anchorX = x
                anchorY = y
                return true
            }
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                val dx = x - anchorX
                val dy = y - anchorY
                val size = minOf(abs(dx), abs(dy))
                if (size >= BoardLocator.MIN_BOARD_SIDE) {
                    val endX = anchorX + sign(dx) * size
                    val endY = anchorY + sign(dy) * size
                    bounds.set(minOf(anchorX, endX), minOf(anchorY, endY), maxOf(anchorX, endX), maxOf(anchorY, endY))
                    invalidate()
                }
                if (event.actionMasked == MotionEvent.ACTION_UP) {
                    parent.requestDisallowInterceptTouchEvent(false)
                    onRegion(region())
                    performClick()
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                parent.requestDisallowInterceptTouchEvent(false)
                return true
            }
            else -> return false
        }
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}
