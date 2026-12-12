package id.fcas.android

import kotlin.math.abs
import kotlin.math.roundToInt

internal object PanelGeometry {
    const val DEFAULT_WIDTH = 192
    const val DEFAULT_HEIGHT = 232
    val WIDTH_RANGE = 144..320
    val HEIGHT_RANGE = 144..352

    data class Area(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width get() = (right - left).coerceAtLeast(1)
        val height get() = (bottom - top).coerceAtLeast(1)
    }

    data class Frame(val x: Int, val y: Int, val width: Int, val height: Int)

    fun boardBottom(row: Int, captureWidth: Int, captureHeight: Int, screen: Area, safe: Area): Int? {
        val captureRatio = captureWidth.toDouble() / captureHeight
        val screenRatio = screen.width.toDouble() / screen.height
        val safeRatio = safe.width.toDouble() / safe.height
        val frame = when {
            abs(captureRatio - screenRatio) <= screenRatio * .03 -> screen
            abs(captureRatio - safeRatio) <= safeRatio * .08 -> safe
            else -> return null
        }
        return frame.top + (row * frame.height.toDouble() / captureHeight).roundToInt()
    }

    fun place(
        area: Area, targetWidth: Int, height: Int, stripHeight: Int, stripWidth: Int,
        docked: Boolean, expanded: Boolean, x: Int, y: Int, boardBottom: Int? = null
    ): Frame {
        val width = (if (expanded) targetWidth else minOf(targetWidth, stripWidth)).coerceIn(1, area.width)
        val clearHeight = if (docked && boardBottom != null) (area.bottom - boardBottom).coerceAtLeast(stripHeight) else area.height
        val windowHeight = minOf(if (expanded) height else stripHeight, clearHeight, area.height).coerceAtLeast(1)
        val left = if (docked) area.left + (area.width - width) / 2
            else x.coerceIn(area.left, (area.right - width).coerceAtLeast(area.left))
        val top = if (docked) area.bottom - windowHeight
            else y.coerceIn(area.top, (area.bottom - windowHeight).coerceAtLeast(area.top))
        return Frame(left, top, width, windowHeight)
    }
}
