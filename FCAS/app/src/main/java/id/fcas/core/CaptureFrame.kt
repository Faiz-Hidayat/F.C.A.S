package id.fcas.core

/** Samples the image interior, where system bars and capture borders are absent. */
internal fun isBlackFrame(width: Int, height: Int, color: (Int, Int) -> Int): Boolean {
    for (row in 1..9) for (col in 1..9) {
        val rgb = color(width * col / 10, height * row / 10)
        if ((rgb ushr 16 and 255) > 12 || (rgb ushr 8 and 255) > 12 || (rgb and 255) > 12) return false
    }
    return true
}
