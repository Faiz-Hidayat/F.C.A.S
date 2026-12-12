package id.fcas.android

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.TypedValue
import android.view.View
import id.fcas.core.StockfishEngine

internal class EvaluationBar(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rail = RectF()
    private var share = .5f
    private var text = "—"
    private var withLabel = true
    var vertical = false
    var whiteAtBottom = true

    fun show(score: StockfishEngine.Score?, whiteToMove: Boolean, withLabel: Boolean = true) {
        share = score?.whiteShare(whiteToMove) ?: .5f
        text = score?.whiteLabel(whiteToMove) ?: "—"
        this.withLabel = withLabel
        contentDescription = "Evaluasi dari sisi putih $text"
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        if (vertical) {
            paint.color = 0xff435149.toInt()
            rail.set(0f, 0f, width.toFloat(), height.toFloat())
            val radius = width / 2f
            canvas.drawRoundRect(rail, radius, radius, paint)
            if (share > 0f) {
                val whiteHeight = height * share
                canvas.save()
                val top = if (whiteAtBottom) height - whiteHeight else 0f
                canvas.clipRect(rail.left, top, rail.right, top + whiteHeight)
                paint.color = 0xffe5ecd9.toInt()
                canvas.drawRoundRect(rail, radius, radius, paint)
                canvas.restore()
            }
            return
        }
        val density = resources.displayMetrics.density
        paint.typeface = Typeface.DEFAULT_BOLD
        paint.textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12f, resources.displayMetrics)
        val labelWidth = if (withLabel) paint.measureText(text) + 9 * density else 0f
        val end = (width - labelWidth).coerceAtLeast(0f)
        val y = height / 2f
        val radius = if (withLabel) 3 * density else 1.75f * density
        rail.set(0f, y - radius, end, y + radius)
        paint.color = 0xff435149.toInt()
        canvas.drawRoundRect(rail, radius, radius, paint)
        if (share > 0f) {
            canvas.save()
            canvas.clipRect(0f, 0f, end * share, height.toFloat())
            paint.color = 0xffe5ecd9.toInt()
            canvas.drawRoundRect(rail, radius, radius, paint)
            canvas.restore()
        }
        paint.color = 0xff202b22.toInt()
        paint.strokeWidth = density
        canvas.drawLine(end / 2f, y - radius, end / 2f, y + radius, paint)
        paint.color = 0xffe5ecd9.toInt()
        if (withLabel) canvas.drawText(text, end + 9 * density, y - (paint.ascent() + paint.descent()) / 2, paint)
    }
}
