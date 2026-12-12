// SPDX-License-Identifier: GPL-3.0-only
// Kotlin inference for Psyyke's A.C.A.S. ScreenBoard weights. See assets/ACAS-SOURCE.txt.
package id.fcas.core

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.exp

internal class SquareNetwork(weights: ByteArray) {
    private class Layer(
        val input: Int, val inputChannels: Int, val channels: Int, val kernel: Int, val stride: Int,
        val weights: FloatArray, val bias: FloatArray
    ) {
        val padded = input + 2
        val output = (padded - kernel) / stride + 1
    }

    private val layers: List<Layer>
    private val hiddenWeights: FloatArray
    private val hiddenBias: FloatArray
    private val classifierWeights: FloatArray
    private val classifierBias: FloatArray

    init {
        require(weights.size == 255236) { "Model bidak tidak sesuai." }
        val source = ByteBuffer.wrap(weights).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        fun take(n: Int) = FloatArray(n) { half(source.get().toInt() and 65535) }
        fun conv(side: Int, cin: Int, cout: Int, k: Int, stride: Int): Layer {
            val original = take(cout * cin * k * k)
            val ordered = FloatArray(original.size)
            for (o in 0 until cout) for (i in 0 until cin) for (p in 0 until k * k) {
                ordered[(p * cin + i) * cout + o] = original[(o * cin + i) * k * k + p]
            }
            return Layer(side, cin, cout, k, stride, ordered, take(cout))
        }
        layers = listOf(conv(32, 3, 16, 4, 2), conv(16, 16, 32, 3, 1), conv(16, 32, 64, 3, 2), conv(8, 64, 64, 3, 2))
        val hidden = take(64 * 1024)
        hiddenWeights = FloatArray(hidden.size)
        for (o in 0 until 64) for (p in 0 until 16) for (i in 0 until 64) {
            hiddenWeights[(p * 64 + i) * 64 + o] = hidden[o * 1024 + i * 16 + p]
        }
        hiddenBias = take(64)
        classifierWeights = take(18 * 64)
        classifierBias = take(18)
        check(!source.hasRemaining())
    }

    inner class Reader {
        private val inputs = layers.map { FloatArray(it.padded * it.padded * it.inputChannels) }
        private val flat = FloatArray(1024)
        private val scratch = FloatArray(64)
        private val hidden = FloatArray(64)
        private val tile = IntArray(TILE * TILE)
        private val probabilities = FloatArray(LABELS.length)
        private val extra = FloatArray(LABELS.length)

        init { inputs[0].fill(.5f) }

        fun classify(pixels: IntArray, square: Int, dx: Int = 0, dy: Int = 0, trimBottom: Int = 0): PieceReading {
            sample(pixels, square, dx, dy, trimBottom)
            if (isFlat()) return PieceReading('.', false)
            predict(probabilities, false)
            if (maxOf(probabilities[4], probabilities[12]) > .30f) {
                predict(extra, true)
                for (i in probabilities.indices) probabilities[i] = (probabilities[i] + extra[i]) * .5f
            }
            val known = probabilities.indices.filter { LABELS[it] != '?' }
            val best = known.maxBy { probabilities[it] }
            val runnerUp = known.filter { it != best }.maxOf { probabilities[it] }
            val chosen = probabilities[best]
            val unknown = (7..8).any { probabilities[it] > chosen } || (15..16).any { probabilities[it] > chosen }
            val uncertain = chosen < .55f || runnerUp > chosen * .65f || unknown
            val options = if (uncertain && !unknown && chosen >= .34f) {
                known.filter { probabilities[it] >= maxOf(.16f, chosen * .52f) }
                    .sortedByDescending { probabilities[it] }.take(3).map { LABELS[it] }.toSet()
            } else emptySet()
            return PieceReading(LABELS[best], uncertain, options)
        }

        fun recheck(pixels: IntArray, square: Int, first: PieceReading, duplicatedKing: Boolean): PieceReading {
            val cropped = classify(pixels, square, trimBottom = 10)
            if (first.piece == '.' && cropped.piece == '.' && !cropped.uncertain) return cropped

            val shiftedUp = classify(pixels, square, dy = -2)
            val shiftedDown = classify(pixels, square, dy = 2)
            if (duplicatedKing) {
                val opposite = if (first.piece == 'K') 'k' else 'K'
                val alternate = listOf(shiftedUp, shiftedDown, cropped,
                    classify(pixels, square, dx = -1, trimBottom = 5),
                    classify(pixels, square, dx = 1, trimBottom = 5))
                if (alternate.any { it.piece == opposite || opposite in it.alternatives }) {
                    return PieceReading(first.piece, true, setOf(first.piece, opposite))
                }
                return first.copy(uncertain = true)
            }
            val intact = listOf(first, shiftedUp, shiftedDown, classify(pixels, square, dx = -2),
                classify(pixels, square, dx = 2))
            if (intact.count { it.piece == first.piece } >= 4) {
                intact.firstOrNull { it.piece == first.piece && !it.uncertain }?.let { return it }
            }
            val votes = listOf(shiftedUp, shiftedDown, cropped)
            return votes.firstOrNull { candidate ->
                !candidate.uncertain && candidate.piece != '.' &&
                    votes.count { it.piece == candidate.piece } >= 2 &&
                    votes.none { !it.uncertain && it.piece != candidate.piece }
            } ?: first
        }

        private fun sample(pixels: IntArray, square: Int, dx: Int, dy: Int, trimBottom: Int) {
            val side = BoardVision.SIDE
            val step = side / 8
            val left = square % 8 * step
            val top = square / 8 * step
            for (y in 0 until TILE) for (x in 0 until TILE) {
                val px = left + ((2 * x + 1) * step / (2 * TILE) + dx).coerceIn(0, step - 1)
                val py = top + ((2 * y + 1) * (step - trimBottom) / (2 * TILE) + dy).coerceIn(0, step - 1)
                tile[y * TILE + x] = pixels[py * side + px]
            }
        }

        private fun isFlat(): Boolean {
            val first = tile[2 * TILE + 2]
            for (y in 2 until TILE - 2) for (x in 2 until TILE - 2) {
                val pixel = tile[y * TILE + x]
                if (abs((first ushr 16 and 255) - (pixel ushr 16 and 255)) > 5 ||
                    abs((first ushr 8 and 255) - (pixel ushr 8 and 255)) > 5 ||
                    abs((first and 255) - (pixel and 255)) > 5
                ) return false
            }
            return true
        }

        private fun predict(out: FloatArray, mirror: Boolean) {
            val input = inputs[0]
            val padded = layers[0].padded
            for (y in 0 until TILE) for (x in 0 until TILE) {
                val pixel = tile[y * TILE + if (mirror) TILE - x - 1 else x]
                val at = ((y + 1) * padded + x + 1) * 3
                input[at] = (pixel ushr 16 and 255) / 255f
                input[at + 1] = (pixel ushr 8 and 255) / 255f
                input[at + 2] = (pixel and 255) / 255f
            }
            for (i in layers.indices) {
                val next = layers.getOrNull(i + 1)
                convolve(layers[i], inputs[i], if (next == null) flat else inputs[i + 1],
                    next?.padded ?: layers[i].output, if (next == null) 0 else 1)
            }
            hiddenBias.copyInto(hidden)
            for (i in flat.indices) {
                val value = flat[i]
                if (value == 0f) continue
                val at = i * 64
                for (k in hidden.indices) hidden[k] += hiddenWeights[at + k] * value
            }
            for (k in hidden.indices) hidden[k] = maxOf(0f, hidden[k])
            for (label in out.indices) {
                var total = classifierBias[label]
                val at = label * 64
                for (k in hidden.indices) total += classifierWeights[at + k] * hidden[k]
                out[label] = total
            }
            val max = out.max()
            var sum = 0f
            for (i in out.indices) {
                val value = exp(out[i] - max)
                out[i] = value
                sum += value
            }
            for (i in out.indices) out[i] /= sum
        }

        private fun convolve(layer: Layer, src: FloatArray, dest: FloatArray, destWidth: Int, border: Int) {
            val cout = layer.channels
            val cin = layer.inputChannels
            for (y in 0 until layer.output) for (x in 0 until layer.output) {
                layer.bias.copyInto(scratch)
                for (ky in 0 until layer.kernel) for (kx in 0 until layer.kernel) {
                    val axis = ((y * layer.stride + ky) * layer.padded + x * layer.stride + kx) * cin
                    val window = (ky * layer.kernel + kx) * cin
                    for (ch in 0 until cin) {
                        val value = src[axis + ch]
                        if (value == 0f) continue
                        val at = (window + ch) * cout
                        for (o in 0 until cout) scratch[o] += layer.weights[at + o] * value
                    }
                }
                val into = ((y + border) * destWidth + x + border) * cout
                for (o in 0 until cout) dest[into + o] = maxOf(scratch[o], 0f)
            }
        }
    }

    private companion object {
        const val TILE = 32
        const val LABELS = ".PNBRQK??pnbrqk???"

        fun half(value: Int): Float {
            val exponent = value ushr 10 and 31
            require(exponent < 31) { "Bobot model tidak valid." }
            val fraction = value and 1023
            val result = if (exponent == 0) Math.scalb(fraction.toFloat(), -24)
            else Math.scalb((1024 + fraction).toFloat(), exponent - 25)
            return if (value and 0x8000 == 0) result else -result
        }
    }
}
