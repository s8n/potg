// SPDX-License-Identifier: GPL-3.0-or-later
package zone.ave.potg.core

import org.junit.Assert.*
import org.junit.Test

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.util.Random

class RasterTest {
    /** Text-like content: blank rows, repeated rows, runs and noise. */
    private fun content(channels: Int, width: Int): (Int) -> ByteArray = { y ->
        val random = Random((y / 3).toLong())
        ByteArray(width * channels) { i ->
            val x = i / channels
            when {
                y % 50 < 20 -> -1
                x % 100 < 50 -> 0
                x % 100 < 60 -> 255.toByte()
                else -> random.nextInt(4).toByte()
            }
        }
    }

    private fun decode(input: DataInputStream, width: Int, height: Int, channels: Int): List<ByteArray> {
        val rows = mutableListOf<ByteArray>()
        while (rows.size < height) {
            val repeats = input.readUnsignedByte() + 1
            val row = ByteArray(width * channels)
            var x = 0
            while (x < width) {
                val code = input.readUnsignedByte()
                assertNotEquals(128, code)
                if (code < 128) {
                    val pixel = ByteArray(channels).also(input::readFully)
                    repeat(code + 1) { pixel.copyInto(row, x++ * channels) }
                } else {
                    input.readFully(row, x * channels, (257 - code) * channels)
                    x += 257 - code
                }
            }
            assertEquals(width, x)
            repeat(repeats) { rows += row }
        }
        assertEquals(height, rows.size)
        return rows
    }

    private fun roundTrip(encoder: PageEncoder, options: PrintOptions, skipFile: Int, header: Int, check: (ByteArray) -> Unit) {
        val w = encoder.window
        val expected = content(encoder.channels, w.width)
        val out = ByteArrayOutputStream()
        RasterJob.write(out, encoder, { _, _, _, _ -> Rows { y, row -> expected(y).copyInto(row) } }, listOf(0, 1), options)
        val input = DataInputStream(ByteArrayInputStream(out.toByteArray()))
        input.skipBytes(skipFile)
        repeat(2) {
            check(ByteArray(header).also(input::readFully))
            decode(input, w.width, w.height, encoder.channels).forEachIndexed { y, row -> assertArrayEquals(expected(y), row) }
        }
        assertEquals(-1, input.read())
    }

    @Test
    fun `urf round trip`() {
        val options = PrintOptions(dpi = 300, duplex = Duplex.LONG_EDGE, paper = Paper.A6)
        for (color in listOf(false, true)) {
            roundTrip(UrfEncoder(options, color, SheetBack.NORMAL, raw = false), options, 12, 32) {
                assertEquals(if (color) 24 else 8, it[0].toInt())
                assertEquals(3, it[2].toInt())
            }
        }
    }

    @Test
    fun `pwg round trip`() {
        val options = PrintOptions(dpi = 300, paper = Paper.A6)
        for (color in listOf(false, true)) roundTrip(PwgEncoder(options, color, SheetBack.NORMAL), options, 4, 1796) {}
    }

    @Test
    fun `packbits round trip`() {
        val random = Random(1)
        repeat(300) { n ->
            val data = ByteArray(1 + n) { (if (n % 2 == 0) random.nextInt(2) else random.nextInt()).toByte() }
            val packed = packBits(data, data.size)
            val out = ByteArrayOutputStream()
            var i = 0
            while (i < packed.size) {
                val c = packed[i++].toInt()
                if (c >= 0) {
                    out.write(packed, i, c + 1)
                    i += c + 1
                } else {
                    repeat(1 - c) { out.write(packed[i].toInt()) }
                    i++
                }
            }
            assertArrayEquals(data, out.toByteArray())
        }
    }
}
