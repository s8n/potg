// SPDX-License-Identifier: GPL-3.0-or-later
package zone.ave.potg.core

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

class CaptTest {
    /** Undoes Hi-SCoA, written from the description in captdriver's SPECS. */
    private class Decompressor(private val data: ByteArray, private val lineSize: Int) {
        private var position = 0
        private fun bit(): Int {
            val byte = data[position / 8].toInt() xor 0x43
            return byte shr (7 - position++ % 8) and 1
        }
        private fun number(bits: Int) = (0 until bits).fold(0) { n, _ -> n shl 1 or bit() }
        private fun ones(limit: Int): Int {
            var n = 0
            while (n < limit && bit() == 1) n++
            return n
        }
        private fun length(): Int = when (val order = ones(6)) {
            6 -> 0
            0 -> if (bit() == 0) 1 else if (bit() == 1) 2 else 3
            else -> (1 shl order + 2) - 1 - number(order + 1)
        }

        fun run(): ByteArray {
            val out = ArrayList<Byte>()
            val stash = ArrayDeque<Byte>()
            var l0 = lineSize
            var l2 = lineSize - 7
            var l3 = 1
            var l5 = 4
            var prefix = 0
            fun copy(from: Int) {
                repeat(prefix + length()) { out += out[out.size - from] }
                prefix = 0
            }
            while (true) when (ones(8)) {
                0 -> copy(l0)
                1 -> {
                    val byte = stash.removeAt(15 - number(4))
                    out += byte
                    stash.addFirst(byte)
                }
                2 -> if (bit() == 1) {
                    out += number(8).toByte()
                    stash.addFirst(out.last())
                } else {
                    copy(l2)
                    l0 = l2.also { l2 = l0 }
                }
                3 -> copy(l3)
                5 -> {
                    copy(l5)
                    l3 = l5.also { l5 = l3 }
                }
                6 -> if (bit() == 1) {
                    out += 0
                    stash.addFirst(0)
                } else {
                    val order = number(2)
                    prefix = 128 * ((1 shl order + 1) - 1 - number(order))
                }
                7 -> {
                    assertEquals(0, number(2))
                    return out.toByteArray()
                }
                else -> fail("Unexpected command")
            }
        }
    }

    /** Behaves like the printer: replies to what has a reply, and lets pages take a while. */
    private class FakePrinter(private val decimalSizes: Boolean = false) {
        val commands = mutableListOf<Int>()
        val pages = mutableListOf<ByteArray>()
        var paper = Int.MAX_VALUE
        private var asleep = true
        private var lineSize = 0
        private var page = ByteArrayOutputStream()
        private var received = 0
        private var fired = 0
        private var out = 0
        private var polls = 0
        private val replies = ArrayDeque<ByteArray>()

        private fun reply(command: Int, data: ByteArray) {
            val size = data.size + 4
            val shown = if (decimalSizes) "$size".toInt(16) else size
            val all = byteArrayOf(command.toByte(), (command shr 8).toByte(), shown.toByte(), (shown shr 8).toByte()) + data
            replies += all.copyOf(6)
            if (all.size > 6) replies += all.copyOfRange(6, all.size)
        }

        private fun status(full: Boolean): ByteArray {
            polls++
            val busy = polls % 5 == 0
            if (out < fired && polls % 3 == 0 && paper > 0) {
                out++
                paper--
            }
            val data = ByteArray(if (full) 84 else 2)
            data[0] = ((if (busy) 0x80 else 0) or (if (asleep) 0x30 else 0) or (if (paper == 0) 2 else 0)).toByte()
            data[1] = 1
            if (full) for ((at, value) in listOf(14 to received, 16 to fired, 18 to out, 20 to out, 34 to received)) data[at] = value.toByte()
            return data
        }

        private fun handle(command: Int, data: ByteArray) {
            commands += command
            assertTrue("The printer still has something to say", replies.isEmpty())
            when (command) {
                0xe0a0 -> reply(command, status(false))
                0xa0a8 -> reply(command, status(true))
                0xa2a0 -> reply(command, byteArrayOf(0, 0, 7, 0))
                0xe0a5 -> reply(command, ByteArray(2)).also { asleep = false }
                0xd0a9 -> {
                    assertFalse(asleep)
                    assertEquals(0xd0a0.toByte(), data[0])
                    lineSize = (data[30].toInt() and 255) or (data[31].toInt() and 255 shl 8)
                }
                0xc0a0 -> page.write(data)
                0xc0a4 -> {
                    received++
                    pages += decode(page.toByteArray())
                    page = ByteArrayOutputStream()
                }
                0xe0a7 -> reply(command, ByteArray(2)).also { fired = data[0].toInt() }
                0xe0a9 -> reply(command, ByteArray(2)).also { assertEquals(7, data[0].toInt()) }
                else -> reply(command, ByteArray(2))
            }
        }

        /** Bands follow each other without a mark, so this finds where each ends by decoding it. */
        private fun decode(data: ByteArray): ByteArray = bandSizes.fold(0 to ByteArray(0)) { (at, all), size ->
            at + size to all + Decompressor(data.copyOfRange(at, at + size), lineSize).run()
        }.also { assertEquals(data.size, it.first) }.second

        var bandSizes = listOf<Int>()

        val output = object : OutputStream() {
            private val buffer = ByteArrayOutputStream()
            override fun write(b: Int) = buffer.write(b)
            override fun write(b: ByteArray, off: Int, len: Int) = buffer.write(b, off, len)
            override fun flush() {
                val all = buffer.toByteArray()
                if (all.isEmpty()) return
                val size = (all[2].toInt() and 255) or (all[3].toInt() and 255 shl 8)
                assertEquals("One command at a time", all.size, size)
                buffer.reset()
                handle((all[0].toInt() and 255) or (all[1].toInt() and 255 shl 8), all.copyOfRange(4, all.size))
            }
        }
        val input = object : InputStream() {
            override fun read() = error("Not used")
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                val next = replies.removeFirstOrNull() ?: return -1
                val n = minOf(len, next.size)
                next.copyInto(b, off, 0, n)
                if (n < next.size) replies.addFirst(next.copyOfRange(n, next.size))
                return n
            }
        }
    }

    private val source = PageSource { page, _, _, _ ->
        Rows { y, row ->
            for (x in row.indices) row[x] = if (y / 90 % 3 == 0 && (x / 37 + y / (page + 3)) % 5 < 2) (x * 7 + y * page).toByte() else -1
        }
    }

    /** What the page should look like, and how large each band of it gets. */
    private fun expected(encoder: CaptEncoder, page: Int): Pair<ByteArray, List<Int>> {
        val window = encoder.window
        val halftoner = Halftoner(window.width, Halftone.DIFFUSION)
        val gray = ByteArray(window.width)
        val bits = ByteArray(window.width / 8)
        val rows = source.open(page, window, Flip.NONE, 1)
        val all = ByteArrayOutputStream()
        for (y in 0 until window.height) {
            rows.read(y, gray)
            halftoner.convert(gray, bits, y)
            all.write(bits)
        }
        val bytes = all.toByteArray()
        val band = 70 * bits.size
        return bytes to (bytes.indices step band).map { HiScoa(bytes.copyOfRange(it, minOf(it + band, bytes.size)), bits.size).compress().size }
    }

    @Test
    fun `every family prints and comes out right`() {
        for (model in CaptModel.entries) for (decimal in listOf(false, true)) {
            val printer = FakePrinter(decimal)
            val encoder = CaptEncoder(PrintOptions(), model, printer.input) {}
            val (page, bands) = expected(encoder, 1)
            printer.bandSizes = bands
            RasterJob.write(printer.output, encoder, source, listOf(1, 1), PrintOptions())
            assertEquals("$model", 2, printer.pages.size)
            for (printed in printer.pages) assertArrayEquals("$model", page, printed)
            assertEquals("$model", 0xe0a9, printer.commands.last())
        }
    }

    @Test
    fun `runs out of paper without hanging`() {
        val printer = FakePrinter().apply { paper = 1 }
        val encoder = CaptEncoder(PrintOptions(), CaptModel.LBP6000, printer.input) {}
        printer.bandSizes = expected(encoder, 0).second
        val error = assertThrows(IOException::class.java) {
            RasterJob.write(printer.output, encoder, source, listOf(0, 0), PrintOptions())
        }
        assertTrue(error.message, error.message!!.startsWith("Out of paper"))
        assertEquals(0xe0a9, printer.commands.last())
    }

    @Test
    fun `canceling while a page prints ends the job`() {
        val printer = FakePrinter()
        var stop = false
        val encoder = CaptEncoder(PrintOptions(), CaptModel.LBP2900, printer.input, { stop }) { if (0xe0a7 in printer.commands) stop = true }
        printer.bandSizes = expected(encoder, 0).second
        assertThrows(PrintCancelled::class.java) {
            RasterJob.write(printer.output, encoder, source, listOf(0, 0), PrintOptions(), { stop })
        }
        assertEquals(0xe0a9, printer.commands.last())
    }

    @Test
    fun `a page that cannot be read leaves the printer alone`() {
        val printer = FakePrinter()
        val broken = PageSource { _, _, _, _ -> Rows { y, _ -> if (y == 100) error("broken") } }
        assertThrows(PageError::class.java) {
            RasterJob.write(printer.output, CaptEncoder(PrintOptions(), CaptModel.LBP2900, printer.input) {}, broken, listOf(0), PrintOptions())
        }
        assertEquals(emptyList<Int>(), printer.commands)
    }
}
