package id.fcas.core

import kotlin.math.abs
import kotlin.math.roundToInt

/** Finds the square bounded by seven evenly spaced grid lines on each axis. */
object BoardLocator {
    const val MAX_IMAGE_SIDE = 896
    const val MIN_BOARD_SIDE = 96

    data class Bounds(val left: Int, val top: Int, val size: Int)
    private data class Peak(val position: Double, val count: Int)
    private data class Grid(val start: Double, val step: Double, val evidence: Int, val error: Double)
    private data class Match(val x: Grid, val y: Grid, val score: Double)

    /** Searches a padded region first so another board elsewhere cannot win a realignment. */
    internal fun near(previous: Bounds, width: Int, height: Int, pixel: (Int, Int) -> Int): Bounds? {
        val margin = (previous.size / 16).coerceIn(8, 56)
        val left = (previous.left - margin).coerceAtLeast(0)
        val top = (previous.top - margin).coerceAtLeast(0)
        val w = minOf(width, previous.left + previous.size + margin) - left
        val h = minOf(height, previous.top + previous.size + margin) - top
        if (minOf(w, h) < MIN_BOARD_SIDE) return null
        val area = IntArray(w * h) { pixel(left + it % w, top + it / w) }
        val found = find(area, w, h, maxOf(MIN_BOARD_SIDE, previous.size - margin)) ?: return null
        val shifted = Bounds(left + found.left, top + found.top, found.size)
        return shifted.takeIf { abs(it.size - previous.size) <= margin &&
            abs(it.left - previous.left) <= margin && abs(it.top - previous.top) <= margin }
    }

    fun find(pixels: IntArray, width: Int, height: Int, minimumSide: Int = MIN_BOARD_SIDE): Bounds? {
        require(width > 0 && height > 0 && pixels.size.toLong() == width.toLong() * height)
        if (minOf(width, height) < minimumSide) return null
        val scale = minOf(1.0, MAX_IMAGE_SIDE.toDouble() / maxOf(width, height))
        val w = (width * scale).roundToInt().coerceAtLeast(1)
        val h = (height * scale).roundToInt().coerceAtLeast(1)
        val frame = if (w == width && h == height) pixels else IntArray(w * h) { i ->
            pixels[((i / w * height + height / 2) / h) * width + (i % w * width + width / 2) / w]
        }
        val minStep = maxOf(6.0, minimumSide * minOf(w.toDouble() / width, h.toDouble() / height) / 8 - .25)
        val maxStep = (minOf(w, h) + 2) / 8.0
        val match = search(frame, w, h, minStep, maxStep, 3) ?: search(frame, w, h, minStep, maxStep, 2)
            ?: return null
        val left = (match.x.start * width / w).roundToInt().coerceIn(0, width - 1)
        val top = (match.y.start * height / h).roundToInt().coerceIn(0, height - 1)
        val steps = match.x.step * width / w + match.y.step * height / h
        val size = minOf((steps * 4).roundToInt(), width - left, height - top)
        return if (size >= minimumSide) Bounds(left, top, size) else null
    }

    private fun search(pixels: IntArray, w: Int, h: Int, minStep: Double, maxStep: Double, radius: Int): Match? {
        val corners = cornerScores(pixels, w, h, radius)
        val xCounts = IntArray(w)
        val yCounts = IntArray(h)
        gatherIntersections(corners, w, h, xCounts, yCounts)
        val rows = grids(yCounts, minStep, maxStep)
        val columns = grids(xCounts, minStep, maxStep)
        var best: Match? = null
        for (x in columns) for (y in rows) {
            val tolerance = maxOf(.65, minOf(x.step, y.step) * .035)
            if (abs(x.step - y.step) > tolerance) continue
            val scale = (x.step + y.step) / 2
            val hits = intersectionHits(corners, w, h, x, y)
            if (hits < 28) continue
            val tiles = checkTiles(pixels, w, h, x, y)
            if (tiles < 48) continue
            // A floating panel can repeat the game board with a cleaner grid.
            // Give a larger, well-supported candidate a head start over that thumbnail.
            val score = hits * 2 + tiles + 36 * scale / maxStep
            val previous = best
            if (previous == null || score > previous.score ||
                score == previous.score && scale > (previous.x.step + previous.y.step) / 2
            ) best = Match(x, y, score)
        }
        return best
    }

    private fun cornerScores(pixels: IntArray, width: Int, height: Int, radius: Int): IntArray {
        val scores = IntArray(pixels.size)
        for (y in radius until height - radius + 1) {
            val up = (y - radius) * width
            val down = (y + radius - 1) * width
            for (x in radius until width - radius + 1) {
                val a = pixels[up + x - radius]
                val b = pixels[up + x + radius - 1]
                val c = pixels[down + x - radius]
                val d = pixels[down + x + radius - 1]
                val contrast = minOf(minOf(distance(a, b), distance(a, c)), minOf(distance(d, b), distance(d, c)))
                if (contrast < 32) continue
                val diagonal = maxOf(distance(a, d), distance(b, c))
                val score = contrast - 2 * diagonal
                if (score >= 25) scores[y * width + x] = score
            }
        }
        return scores
    }

    // A corner produces several adjacent positive responses. Count their weighted centroid once.
    private fun gatherIntersections(scores: IntArray, w: Int, h: Int, xs: IntArray, ys: IntArray) {
        val queue = IntArray(scores.size)
        for (index in scores.indices) {
            if (scores[index] <= 0) continue
            var head = 0
            var tail = 1
            queue[0] = index
            scores[index] = -scores[index]
            var xSum = 0L
            var ySum = 0L
            var weights = 0L
            while (head < tail) {
                val at = queue[head++]
                val x = at % w
                val y = at / w
                val strength = -scores[at]
                xSum += x.toLong() * strength
                ySum += y.toLong() * strength
                weights += strength
                for (ny in maxOf(0, y - 1)..minOf(h - 1, y + 1)) {
                    for (nx in maxOf(0, x - 1)..minOf(w - 1, x + 1)) {
                        val next = ny * w + nx
                        if (scores[next] > 0) {
                            scores[next] = -scores[next]
                            queue[tail++] = next
                        }
                    }
                }
            }
            xs[((xSum + weights / 2) / weights).toInt()]++
            ys[((ySum + weights / 2) / weights).toInt()]++
        }
    }

    private fun grids(counts: IntArray, minStep: Double, maxStep: Double): List<Grid> {
        val peaks = mutableListOf<Peak>()
        val weights = IntArray(counts.size) { i ->
            (maxOf(0, i - 2)..minOf(counts.lastIndex, i + 2)).sumOf { counts[it] * (3 - abs(i - it)) }
        }
        while (peaks.size < 60) {
            val at = weights.indices.maxBy { weights[it] }
            if (weights[at] < 7) break
            val range = maxOf(0, at - 2)..minOf(counts.lastIndex, at + 2)
            val total = range.sumOf { counts[it] }
            if (total >= 3) peaks += Peak(range.sumOf { counts[it] * it }.toDouble() / total, total)
            for (i in maxOf(0, at - 4)..minOf(counts.lastIndex, at + 4)) weights[i] = 0
        }
        peaks.sortBy { it.position }
        val nearest = arrayOfNulls<Peak>(counts.size)
        for (peak in peaks) {
            val at = peak.position.roundToInt()
            for (i in maxOf(0, at - 2)..minOf(counts.lastIndex, at + 2)) {
                val current = nearest[i]
                if (current == null || abs(i - peak.position) < abs(i - current.position)) nearest[i] = peak
            }
        }
        val options = mutableMapOf<Pair<Int, Int>, Grid>()
        for (i in peaks.indices) for (j in i + 1 until peaks.size) {
            val lhs = peaks[i].position
            val distance = peaks[j].position - lhs
            for (gap in 4..6) {
                val step = distance / gap
                if (step < minStep || step > maxStep) continue
                for (offset in 0..6 - gap) {
                    val first = lhs - offset * step
                    if (first - step < -3 || first + 7 * step > counts.size + 3) continue
                    val grid = fitGrid(first, step, nearest) ?: continue
                    val key = (grid.start / 2).roundToInt() to (grid.step * 3).roundToInt()
                    val prior = options[key]
                    if (prior == null || grid.evidence - grid.error * 2 > prior.evidence - prior.error * 2) options[key] = grid
                }
            }
        }
        return options.values.sortedByDescending { it.evidence - it.error * 2 }.take(32)
    }

    private fun fitGrid(first: Double, step: Double, nearby: Array<Peak?>): Grid? {
        var n = 0
        var sumIndex = 0
        var sumSquares = 0
        var sumPosition = 0.0
        var sumProduct = 0.0
        var evidence = 0
        var error = 0.0
        for (i in 0..6) {
            val expected = first + i * step
            val peak = nearby.getOrNull(expected.roundToInt()) ?: continue
            if (abs(peak.position - expected) > 2.1) continue
            n++
            sumIndex += i
            sumSquares += i * i
            sumPosition += peak.position
            sumProduct += i * peak.position
            evidence += 9 + minOf(peak.count, 8)
            error += abs(peak.position - expected)
        }
        if (n < 5) return null
        val spacing = (n * sumProduct - sumIndex * sumPosition) / (n * sumSquares - sumIndex * sumIndex)
        val intercept = (sumPosition - spacing * sumIndex) / n - spacing
        if (intercept < -2 || intercept + spacing * 8 > nearby.size + 2) return null
        return Grid(intercept, spacing, evidence, error)
    }

    private fun intersectionHits(corners: IntArray, w: Int, h: Int, x: Grid, y: Grid): Int {
        fun hasCorner(col: Int, row: Int): Boolean {
            val px = (x.start + col * x.step).roundToInt()
            val py = (y.start + row * y.step).roundToInt()
            for (iy in maxOf(0, py - 2)..minOf(h - 1, py + 2)) {
                for (ix in maxOf(0, px - 2)..minOf(w - 1, px + 2)) if (corners[iy * w + ix] != 0) return true
            }
            return false
        }
        // A line of more corners outside the rectangle indicates a sub-grid of a larger mosaic.
        if ((1..7).count { hasCorner(0, it) } >= 4 || (1..7).count { hasCorner(8, it) } >= 4 ||
            (1..7).count { hasCorner(it, 0) } >= 4 || (1..7).count { hasCorner(it, 8) } >= 4
        ) return 0
        val columns = IntArray(7)
        var rows = 0
        var hits = 0
        for (row in 1..7) {
            var line = 0
            for (col in 1..7) if (hasCorner(col, row)) {
                columns[col - 1]++
                line++
            }
            if (line >= 3) rows++
            hits += line
        }
        return if (rows >= 6 && columns.count { it >= 3 } >= 6) hits else 0
    }

    private fun checkTiles(pixels: IntArray, width: Int, height: Int, x: Grid, y: Grid): Int {
        val samples = IntArray(64 * 4)
        val colors = Array(2) { Array(3) { IntArray(32) } }
        for (square in 0 until 64) {
            val palette = colors[(square / 8 + square % 8) and 1]
            for (i in 0..3) {
                val px = (x.start + (square % 8 + if (i and 1 == 0) .18 else .82) * x.step).toInt()
                val py = (y.start + (square / 8 + if (i and 2 == 0) .18 else .82) * y.step).toInt()
                if (px !in 0 until width || py !in 0 until height) return 0
                val color = pixels[py * width + px]
                samples[square * 4 + i] = color
                palette[0][color ushr 19 and 31]++
                palette[1][color ushr 11 and 31]++
                palette[2][color ushr 3 and 31]++
            }
        }
        fun median(hist: IntArray): Int {
            var subtotal = 0
            for (i in hist.indices) {
                subtotal += hist[i]
                if (subtotal >= 64) return i * 8 + 4
            }
            return 255
        }
        val background = colors.map { (r, g, b) -> (median(r) shl 16) or (median(g) shl 8) or median(b) }
        val contrast = distance(background[0], background[1])
        if (contrast < 35) return 0
        val threshold = maxOf(25, contrast * 45 / 100)
        val edges = IntArray(4)
        var count = 0
        for (square in 0 until 64) {
            val row = square / 8
            val col = square % 8
            val expected = background[(row + col) and 1]
            if ((0..3).count { distance(expected, samples[square * 4 + it]) <= threshold } < 2) continue
            if (col == 0) edges[0]++
            if (col == 7) edges[1]++
            if (row == 0) edges[2]++
            if (row == 7) edges[3]++
            count++
        }
        return if (edges.all { it >= 5 }) count else 0
    }

    private fun distance(a: Int, b: Int): Int = abs((a ushr 16 and 255) - (b ushr 16 and 255)) +
        abs((a ushr 8 and 255) - (b ushr 8 and 255)) + abs((a and 255) - (b and 255))
}
