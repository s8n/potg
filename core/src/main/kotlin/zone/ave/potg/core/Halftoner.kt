// SPDX-License-Identifier: GPL-3.0-or-later
package zone.ave.potg.core

import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Turns gray rows (0 black, 255 white) into 1-bit rows (1 black, most significant bit first).
 * Pure black and white are always kept exactly, so text stays solid and blank rows stay blank.
 * Grays are made lighter first, by more for a higher [lightness], as toner spreads around every dot.
 */
class Halftoner(private val width: Int, private val mode: Halftone, lightness: Int = 0) {
    private val tones = tones(mode, lightness)
    private var error = IntArray(width + 2)
    private var nextError = IntArray(width + 2)

    fun convert(gray: ByteArray, bits: ByteArray, y: Int) {
        bits.fill(0)
        when (mode) {
            Halftone.DIFFUSION -> diffuse(gray, bits, y)
            Halftone.DOTS -> dots(gray, bits, y)
        }
    }

    /** Floyd-Steinberg, alternating direction on each row. */
    private fun diffuse(gray: ByteArray, bits: ByteArray, y: Int) {
        nextError.fill(0)
        val step = if (y % 2 == 0) 1 else -1
        var x = if (step == 1) 0 else width - 1
        repeat(width) {
            val g = tones[gray[x].toInt() and 255]
            if (g == 0) {
                set(bits, x)
            } else if (g != 255) {
                val value = g + error[x + 1] / 16
                val black = value < 128
                if (black) set(bits, x)
                val e = if (black) value else value - 255
                error[x + 1 + step] += e * 7
                nextError[x + 1 - step] += e * 3
                nextError[x + 1] += e * 5
                nextError[x + 1 + step] += e
            }
            x += step
        }
        val swap = error
        error = nextError
        nextError = swap
    }

    private fun dots(gray: ByteArray, bits: ByteArray, y: Int) {
        val thresholds = SCREEN[y and 7]
        for (x in 0 until width) {
            if (tones[gray[x].toInt() and 255] < thresholds[x and 7]) set(bits, x)
        }
    }

    private fun set(bits: ByteArray, x: Int) {
        bits[x shr 3] = (bits[x shr 3].toInt() or (0x80 shr (x and 7))).toByte()
    }

    companion object {
        /** How far the lightness can be changed either way. */
        const val MAX_LIGHTNESS = 4

        /**
         * If toner makes every dot [growth] times as large and dots fall anywhere, the share of paper that stays
         * white is what was left white to the power of [growth]. This sends fewer dots to make up for that.
         * The values are estimates; tiny scattered dots grow by more than clustered ones.
         */
        internal fun tones(mode: Halftone, lightness: Int): IntArray {
            val growth = (if (mode == Halftone.DIFFUSION) 1.8 else 1.35) * 1.3.pow(lightness)
            return IntArray(256) { g ->
                if (g == 0 || g == 255) g else (255 * (g / 255.0).pow(1 / growth)).roundToInt().coerceIn(1, 254)
            }
        }

        /** An 8x8 clustered-dot screen at 45 degrees, scaled so that 0 is always black and 255 never is. */
        private val SCREEN: Array<IntArray> = arrayOf(
            intArrayOf(24, 10, 12, 26, 35, 47, 49, 37),
            intArrayOf(8, 0, 2, 14, 45, 59, 61, 51),
            intArrayOf(22, 6, 4, 16, 43, 57, 63, 53),
            intArrayOf(30, 20, 18, 28, 33, 41, 55, 39),
            intArrayOf(34, 46, 48, 36, 25, 11, 13, 27),
            intArrayOf(44, 58, 60, 50, 9, 1, 3, 15),
            intArrayOf(42, 56, 62, 52, 23, 7, 5, 17),
            intArrayOf(32, 40, 54, 38, 31, 21, 19, 29),
        ).map { row -> IntArray(8) { 255 - row[it] * 254 / 63 } }.toTypedArray()
    }
}

/** A part of a page, in pixels of its [RasterWindow], that gets its own dots whatever the job's options are. */
data class DotSample(val x: Int, val y: Int, val width: Int, val height: Int, val mode: Halftone, val lightness: Int)

/** Turns [samples] into black and white in advance. Encoders keep those exactly, so their own settings do not matter there. */
class SampledRows(private val rows: Rows, samples: List<DotSample>) : Rows {
    private class Sample(val area: DotSample) {
        val halftoner = Halftoner(area.width, area.mode, area.lightness)
        val gray = ByteArray(area.width)
        val bits = ByteArray((area.width + 7) / 8)
    }

    private val samples = samples.filter { it.width > 0 && it.height > 0 }.map(::Sample)

    override fun read(y: Int, row: ByteArray) {
        rows.read(y, row)
        for (sample in samples) {
            val area = sample.area
            if (y !in area.y until area.y + area.height) continue
            row.copyInto(sample.gray, 0, area.x, area.x + area.width)
            sample.halftoner.convert(sample.gray, sample.bits, y)
            for (i in 0 until area.width) {
                val black = sample.bits[i shr 3].toInt() shr (7 - (i and 7)) and 1 == 1
                row[area.x + i] = if (black) 0 else -1
            }
        }
    }
}
