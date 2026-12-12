package id.fcas.core

import kotlin.math.abs

/** Recognizes a calibrated set of 2D pieces on a cropped, square board. */
class BoardVision private constructor(
    private val templates: List<Template>, private val network: SquareNetwork? = null,
    private val emptyLimits: IntArray = intArrayOf(MIN_FOREGROUND, MIN_FOREGROUND)
) {
    data class Reading(val pieces: String, val reviewSquares: Set<Int>, val alternatives: Map<Int, Set<Char>> = emptyMap()) {
        internal fun disputedSquares(previous: String): List<Int> {
            val duplicateKings = pieces.indices.filter { square ->
                pieces[square] in "Kk" && pieces.indexOf(pieces[square]) != pieces.lastIndexOf(pieces[square])
            }
            return (reviewSquares + duplicateKings).filter { pieces[it] != previous[it] }
        }
    }
    data class StartingPosition(val vision: BoardVision, val whiteAtBottom: Boolean)
    internal data class SourceReading(val reading: Reading, val whiteAtBottom: Boolean)

    data class FrameReading(val reading: Reading, val reclassified: Int)

    fun read(pixels: IntArray, whiteAtBottom: Boolean): Reading =
        streaming(whiteAtBottom).read(pixels).reading

    fun streaming(whiteAtBottom: Boolean): StreamReader = StreamReader(whiteAtBottom)

    /** Resolves coordinates in a preview taken after play has already begun. */
    internal fun verifySource(
        pixels: IntArray, reading: Reading, assumedWhiteAtBottom: Boolean, inferOrientation: Boolean
    ): SourceReading {
        val rotated = if (inferOrientation && !hasHomeFormation(reading)) {
            Reading(reading.pieces.reversed(), reading.reviewSquares.mapTo(mutableSetOf()) { 63 - it },
                reading.alternatives.mapKeys { (square, _) -> 63 - square }).takeIf { reversed ->
                hasHomeFormation(reversed) || backgroundColors(pixels, assumedWhiteAtBottom).let { colors ->
                    !PositionContext.directionalMove(reading, colors) &&
                        PositionContext.directionalMove(reversed, colors.reversedArray())
                }
            }
        } else null
        val side = assumedWhiteAtBottom xor (rotated != null)
        val observed = verifyOpeningRanks(pixels, rotated ?: reading, side)
        val checks = observed.reviewSquares.toList()
        val checked = if (checks.size in 1..6) streaming(side).verify(pixels, observed, checks, resample = true) else observed
        return SourceReading(checked, side)
    }

    private fun verifyOpeningRanks(pixels: IntArray, observed: Reading, side: Boolean): Reading {
        if (!hasHomeFormation(observed)) return observed

        val ranks = BACK_RANKS
        if (ranks.any { observed.pieces[it].lowercaseChar() != START[it].lowercaseChar() }) {
            return observed
        }
        val mismatches = ranks.filter { observed.pieces[it] != START[it] }
        if (mismatches.isEmpty()) {
            return observed.copy(reviewSquares = observed.reviewSquares - ranks, alternatives = observed.alternatives - ranks)
        }
        val king = mismatches.singleOrNull()?.takeIf { START[it] in "Kk" } ?: return observed
        val checked = streaming(side).verify(pixels, observed, listOf(king), resample = true)
        if (checked.pieces[king] != START[king] && START[king] !in checked.alternatives[king].orEmpty()) {
            return observed
        }
        val pieces = checked.pieces.replaceRange(king, king + 1, START[king].toString())
        return Reading(pieces, checked.reviewSquares - ranks, checked.alternatives - ranks)
    }

    private fun hasHomeFormation(reading: Reading): Boolean {
        val (pieces, review) = reading
        return (48..55).count { it !in review && pieces[it] == 'P' } >= 4 &&
            (8..15).count { it !in review && pieces[it] == 'p' } >= 4 &&
            (56..63).count { it !in review && pieces[it] in "RNBQK" } >= 2 &&
            (0..7).count { it !in review && pieces[it] in "rnbqk" } >= 2
    }

    inner class StreamReader internal constructor(private val whiteAtBottom: Boolean) {
        private val reference = IntArray(SIDE * SIDE)
        private val result = CharArray(64)
        private val review = BooleanArray(64)
        private val possibilities = arrayOfNulls<Set<Char>>(64)
        private val distances = IntArray(PIECE_LABELS.length)
        private val trainedReader = network?.Reader()
        private var cached: Reading? = null

        internal fun invalidate() {
            cached = null
        }

        internal fun seedVerified(pixels: IntArray, pieces: String) {
            require(pixels.size == reference.size && pieces.length == result.size)
            pixels.copyInto(reference)
            pieces.toCharArray(result)
            review.fill(false)
            possibilities.fill(null)
            cached = Reading(pieces, emptySet())
        }

        fun read(pixels: IntArray): FrameReading {
            val extractor = if (trainedReader == null) Extractor(pixels) else null
            var reclassified = 0
            for (screenSquare in 0 until 64) {
                if (cached != null && !changed(pixels, screenSquare)) continue
                reclassified++
                val boardSquare = index(screenSquare, whiteAtBottom)
                val (piece, needsReview, alternatives) = trainedReader?.classify(pixels, screenSquare)
                    ?: classify(checkNotNull(extractor).extract(screenSquare), emptyLimits[parity(screenSquare)], distances)
                result[boardSquare] = piece
                review[boardSquare] = needsReview
                possibilities[boardSquare] = alternatives.takeIf { needsReview && it.isNotEmpty() }
                remember(pixels, screenSquare)
            }
            if (reclassified > 0) {
                cached = Reading(result.concatToString(), review.indices.filterTo(mutableSetOf()) { review[it] },
                    possibilities.indices.mapNotNull { i -> possibilities[i]?.let { i to it } }.toMap())
            }
            return FrameReading(checkNotNull(cached), reclassified)
        }

        internal fun verify(pixels: IntArray, reading: Reading, squares: List<Int>, resample: Boolean = false): Reading {
            val trained = trainedReader ?: return reading
            val updated = reading.pieces.toCharArray()
            val stillUncertain = reading.reviewSquares.toMutableSet()
            val alternatives = reading.alternatives.toMutableMap()
            for (square in squares) {
                val screenSquare = index(square, whiteAtBottom)
                val initial = trained.classify(pixels, screenSquare)
                val label = initial.piece
                val duplicatedKing = label in "Kk" && reading.pieces.indices.any { it != square && reading.pieces[it] == label }
                val (piece, uncertain, other) = if (resample && (initial.uncertain || duplicatedKing)) {
                    trained.recheck(pixels, screenSquare, initial, duplicatedKing)
                } else initial
                if (!uncertain) {
                    updated[square] = piece
                    stillUncertain.remove(square)
                    alternatives.remove(square)
                } else if (piece == updated[square]) {
                    stillUncertain.add(square)
                    val common = alternatives[square]?.intersect(other).orEmpty()
                    if (resample && duplicatedKing && other.size > 1) alternatives[square] = other
                    else if (common.isNotEmpty()) alternatives[square] = common
                    else if (resample && other.isNotEmpty()) alternatives[square] = other
                }
            }
            return Reading(updated.concatToString(), stillUncertain, alternatives)
        }

        internal fun rememberVerified(verified: String, evidence: Reading) {
            val original = cached ?: return
            val corrected = verified.indices.filterTo(mutableSetOf()) { square ->
                val piece = verified[square]
                original.pieces[square] != piece &&
                    (evidence.pieces[square] == piece || piece in evidence.alternatives[square].orEmpty())
            }
            if (corrected.isEmpty()) return
            for (square in corrected) {
                result[square] = verified[square]
                review[square] = false
                possibilities[square] = null
            }
            cached = Reading(result.concatToString(), original.reviewSquares - corrected, original.alternatives - corrected)
        }

        private fun changed(pixels: IntArray, square: Int): Boolean {
            val left = square % 8 * SQUARE_SIDE
            val top = square / 8 * SQUARE_SIDE
            var differences = 0
            for (y in top + 3 until top + SQUARE_SIDE - 2 step 3) {
                for (x in left + 3 until left + SQUARE_SIDE - 2 step 3) {
                    val i = y * SIDE + x
                    if (colorDistance(reference[i], pixels[i]) > 44 && ++differences >= 2) return true
                }
            }
            return false
        }

        private fun remember(pixels: IntArray, square: Int) {
            val left = square % 8 * SQUARE_SIDE
            val top = square / 8 * SQUARE_SIDE
            for (y in top + 3 until top + SQUARE_SIDE - 2 step 3) {
                for (x in left + 3 until left + SQUARE_SIDE - 2 step 3) {
                    val i = y * SIDE + x
                    reference[i] = pixels[i]
                }
            }
        }
    }

    private fun classify(sample: Features, emptyLimit: Int, distances: IntArray): PieceReading {
        if (sample.foreground < emptyLimit) return PieceReading('.', false)
        distances.fill(Int.MAX_VALUE)
        for (template in templates) {
            val distance = distance(sample, template.features)
            if (distance < distances[template.label]) distances[template.label] = distance
        }
        var best = 0
        var runnerUp = Int.MAX_VALUE
        for (candidate in 1 until distances.size) {
            if (distances[candidate] < distances[best]) {
                runnerUp = distances[best]
                best = candidate
            } else if (distances[candidate] < runnerUp) {
                runnerUp = distances[candidate]
            }
        }
        val needsReview = distances[best] > 24 * FEATURES_PER_SQUARE ||
            runnerUp - distances[best] < 2 * FEATURES_PER_SQUARE
        val options = if (needsReview && distances[best] <= 24 * FEATURES_PER_SQUARE) {
            distances.indices.filter { distances[it] <= distances[best] + 3 * FEATURES_PER_SQUARE }
                .sortedBy { distances[it] }.take(3).map { PIECE_LABELS[it] }.toSet()
        } else emptySet()
        return PieceReading(PIECE_LABELS[best], needsReview, options)
    }

    private data class Template(val label: Int, val features: Features)
    private data class Features(val values: ShortArray, val foreground: Int)

    private class Extractor(private val pixels: IntArray) {
        private val bins = IntArray(4096)

        init { require(pixels.size == SIDE * SIDE) { "Ukuran citra papan tidak sesuai." } }

        fun extract(square: Int): Features {
            val left = square % 8 * SQUARE_SIDE
            val top = square / 8 * SQUARE_SIDE
            val background = background(left, top)
            val values = ShortArray(FEATURES_PER_SQUARE)
            var foreground = 0
            for (row in 0 until SAMPLE_SIDE) {
                val y = top + SAMPLE_INSET + row * SAMPLE_SPAN / (SAMPLE_SIDE - 1)
                for (col in 0 until SAMPLE_SIDE) {
                    val x = left + SAMPLE_INSET + col * SAMPLE_SPAN / (SAMPLE_SIDE - 1)
                    val color = pixels[y * SIDE + x]
                    val value = if (colorDistance(color, background) > BACKGROUND_TOLERANCE) {
                        foreground++
                        (77 * red(color) + 150 * green(color) + 29 * blue(color)) / 256
                    } else -1
                    values[row * SAMPLE_SIDE + col] = value.toShort()
                }
            }
            return Features(values, foreground)
        }

        fun background(x: Int, y: Int, margin: Int = BACKGROUND_INSET): Int {
            bins.fill(0)
            var best = 0
            var color = 0
            fun count(px: Int, py: Int, weight: Int) {
                val rgb = pixels[py * SIDE + px]
                val bin = (red(rgb) shr 4 shl 8) or (green(rgb) shr 4 shl 4) or (blue(rgb) shr 4)
                bins[bin] += weight
                val count = bins[bin]
                if (count > best) {
                    best = count
                    color = rgb
                }
            }
            val farEdge = SQUARE_SIDE - margin - 1
            // The rim of a beveled board may be a different color from the square.
            for (offset in BACKGROUND_INSET until SQUARE_SIDE - BACKGROUND_INSET step 2) {
                // Samples near the corners are less likely to be part of a wide piece.
                val weight = if (minOf(offset, SQUARE_SIDE - 1 - offset) <= SQUARE_SIDE / 3) 3 else 1
                count(x + offset, y + margin, weight)
                count(x + offset, y + farEdge, weight)
                count(x + margin, y + offset, weight)
                count(x + farEdge, y + offset, weight)
            }
            return color
        }
    }

    companion object {
        const val SIDE = 320
        private const val SQUARE_SIDE = SIDE / 8
        private const val SAMPLE_SIDE = 18
        private const val SAMPLE_INSET = 4
        private const val SAMPLE_SPAN = SQUARE_SIDE - 2 * SAMPLE_INSET - 1
        private const val FEATURES_PER_SQUARE = SAMPLE_SIDE * SAMPLE_SIDE
        private const val MIN_FOREGROUND = 16
        private const val MAX_STARTING_TEXTURE = 24
        private const val BACKGROUND_INSET = 7
        private const val BACKGROUND_TOLERANCE = 52
        private const val PIECE_LABELS = "PNBRQKpnbrqk"
        private val BACK_RANKS = (0..7).toSet() + (56..63)
        const val START = "rnbqkbnrpppppppp................................PPPPPPPPRNBQKBNR"

        fun generic(weights: ByteArray) = BoardVision(emptyList(), SquareNetwork(weights))

        fun backgroundColors(pixels: IntArray, whiteAtBottom: Boolean): IntArray {
            val extractor = Extractor(pixels)
            return IntArray(64) { square ->
                val screen = index(square, whiteAtBottom)
                extractor.background(screen % 8 * SQUARE_SIDE, screen / 8 * SQUARE_SIDE)
            }
        }

        fun calibrate(pixels: IntArray, whiteAtBottom: Boolean): BoardVision =
            calibrate(Array(64, Extractor(pixels)::extract), whiteAtBottom)

        fun recognizeStartingPosition(pixels: IntArray, verifier: () -> BoardVision): StartingPosition? {
            val start = startingPattern(pixels) ?: return null
            val reader = verifier().network?.Reader() ?: return null
            val disputed = mutableListOf<Pair<Int, Char>>()
            // A symmetric back rank verifies geometry, not the identities of its pieces.
            for (square in START.indices) {
                val expected = START[square]
                if (expected == '.') continue
                val screenSquare = index(square, start.whiteAtBottom)
                val observed = reader.classify(pixels, screenSquare)
                if (observed.matches(expected)) continue
                if (!observed.uncertain || disputed.size == 4) return null
                disputed += screenSquare to expected
            }
            disputedSquares@ for ((square, expected) in disputed) {
                // One-pixel changes from crop and downsampling can change a weak prediction.
                var supportingViews = 0
                for ((dx, dy) in verificationOffsets) {
                    val reading = reader.classify(pixels, square, dx, dy)
                    if (!reading.matches(expected)) continue
                    if (!reading.uncertain || ++supportingViews == 2) continue@disputedSquares
                }
                return null
            }
            return start
        }

        private val verificationOffsets = listOf(0 to -1, 0 to 1, -1 to 0, 1 to 0,
            -1 to -1, 1 to -1, -1 to 1, 1 to 1)

        private fun PieceReading.matches(expected: Char): Boolean =
            piece == expected || uncertain && piece.lowercaseChar() == expected.lowercaseChar()

        internal fun startingPattern(pixels: IntArray): StartingPosition? {
            val squares = Array(64, Extractor(pixels)::extract)
            val emptyLimits = startingEmptyLimits(squares) ?: return null
            if (squares.indices.any { (it < 16 || it >= 48) && squares[it].foreground < emptyLimits[parity(it)] }) return null
            val top = sideBrightness(squares, 0)
            val bottom = sideBrightness(squares, 48)
            if (abs(top - bottom) < 26) return null
            if (!looksLikeBackRank(squares, 0) || !looksLikeBackRank(squares, 56)) return null
            val whiteAtBottom = bottom > top
            return StartingPosition(calibrate(squares, whiteAtBottom, emptyLimits), whiteAtBottom)
        }

        private fun sideBrightness(squares: Array<Features>, start: Int): Int {
            val values = (start until start + 16).map { square ->
                val sample = squares[square]
                sample.values.sumOf { maxOf(0, it.toInt()) } / sample.foreground
            }.sorted()
            return (values[7] + values[8]) / 2
        }

        private fun looksLikeBackRank(squares: Array<Features>, start: Int): Boolean {
            return (0..2).count { file ->
                val other = 7 - file
                val pair = distance(squares[start + file], squares[start + other])
                (0..7).filter { it != file && it != other }.count { candidate ->
                    pair < distance(squares[start + file], squares[start + candidate]) &&
                        pair < distance(squares[start + other], squares[start + candidate])
                } >= 4
            } >= 2
        }

        private fun startingEmptyLimits(squares: Array<Features>): IntArray? {
            val noise = IntArray(2)
            for (square in 16..47) {
                val count = squares[square].foreground
                if (count > MAX_STARTING_TEXTURE) return null
                val color = parity(square)
                noise[color] = maxOf(noise[color], count)
            }
            return IntArray(2) { maxOf(MIN_FOREGROUND, noise[it] + 4) }
        }

        private fun calibrate(
            squares: Array<Features>, whiteAtBottom: Boolean,
            emptyLimits: IntArray = startingEmptyLimits(squares) ?: intArrayOf(MIN_FOREGROUND, MIN_FOREGROUND)
        ): BoardVision {
            val templates = mutableListOf<Template>()
            for (screenSquare in 0 until 64) {
                val boardSquare = index(screenSquare, whiteAtBottom)
                val piece = START[boardSquare]
                val features = squares[screenSquare]
                require((features.foreground >= emptyLimits[parity(screenSquare)]) == (piece != '.')) {
                    val name = "${'a' + boardSquare % 8}${8 - boardSquare / 8}"
                    "Kalibrasi gagal di $name. Pilih posisi awal dan rapikan batas papan."
                }
                if (piece != '.') templates += Template(PIECE_LABELS.indexOf(piece), features)
            }
            return BoardVision(templates, emptyLimits = emptyLimits)
        }

        private fun parity(square: Int) = (square / 8 + square % 8) and 1

        private fun index(square: Int, whiteAtBottom: Boolean): Int =
            if (whiteAtBottom) square else 63 - square

        private fun distance(a: Features, b: Features): Int {
            var total = 0
            for (i in a.values.indices) {
                val x = a.values[i].toInt()
                val y = b.values[i].toInt()
                if (x != y) total += if (x < 0 || y < 0) 150 else abs(x - y)
            }
            return total
        }

        private fun colorDistance(a: Int, b: Int): Int =
            abs(red(a) - red(b)) + abs(green(a) - green(b)) + abs(blue(a) - blue(b))

        private fun red(color: Int) = color ushr 16 and 255
        private fun green(color: Int) = color ushr 8 and 255
        private fun blue(color: Int) = color and 255
    }
}

internal data class PieceReading(val piece: Char, val uncertain: Boolean, val alternatives: Set<Char> = emptySet())
