package id.fcas.android

import android.graphics.Bitmap
import id.fcas.core.BoardLocator
import id.fcas.core.BoardVision

data class BoardRegion(val left: Int, val top: Int, val size: Int) {
    fun fits(width: Int, height: Int) = left >= 0 && top >= 0 && size >= BoardLocator.MIN_BOARD_SIDE &&
        left + size <= width && top + size <= height

    companion object {
        fun detect(bitmap: Bitmap, minimumSide: Int = BoardLocator.MIN_BOARD_SIDE): BoardRegion? {
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            val bounds = BoardLocator.find(pixels, bitmap.width, bitmap.height, minimumSide) ?: return null
            return BoardRegion(bounds.left, bounds.top, bounds.size)
        }

        fun center(width: Int, height: Int): BoardRegion {
            val side = minOf(width, height)
            return BoardRegion((width - side) / 2, (height - side) / 2, side)
        }
    }

    fun read(bitmap: Bitmap): IntArray {
        require(fits(bitmap.width, bitmap.height)) { "Area papan tidak pas. Tandai ulang batas 8×8." }
        val pixels = IntArray(size * size)
        bitmap.getPixels(pixels, 0, size, left, top, size, size)
        val side = BoardVision.SIDE
        return IntArray(side * side) { i -> pixels[sampleCoordinate(i / side, size) * size + sampleCoordinate(i % side, size)] }
    }
}

internal fun sampleCoordinate(output: Int, inputSize: Int) =
    (2 * output + 1) * inputSize / (2 * BoardVision.SIDE)
