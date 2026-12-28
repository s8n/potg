// SPDX-License-Identifier: GPL-3.0-or-later
//
// Ported to Kotlin from brlaser (src/job.cc, src/line.cc, src/block.h),
// Copyright 2013 Peter De Wachter, licensed GPL-2.0-or-later.
// https://github.com/Owl-Maintain/brlaser
package zone.ave.potg.core

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import kotlin.math.min
import kotlin.math.roundToInt

/** Brother's host-based raster format, reported as HBP or XL2HB in the device ID. */
class HbpEncoder(private val options: PrintOptions) : PageEncoder {
    override val window = options.run {
        // The margins brlaser's PPDs use: 8 pt on three sides and 16 pt at the top.
        val px = { pt: Double -> (pt * dpi / 72).roundToInt() }
        RasterWindow(px(8.0), px(16.0), px(paper.widthPt - 16), px(paper.heightPt - 24), dpi)
    }
    override val sheetBack = SheetBack.ROTATED

    private val name = pjlJobName(options.jobName)
    private var firstPage = true

    override fun begin(out: OutputStream, totalPages: Int) {
        out.write(ByteArray(128))
        out.ascii("$UEL@PJL\n@PJL JOB NAME=\"$name\"\n")
    }

    override fun end(out: OutputStream) {
        out.ascii("$UEL@PJL\n@PJL EOJ NAME=\"$name\"\n$UEL\n")
    }

    override fun abortPage(out: OutputStream) = out.ascii("1030M\u000c")

    private fun pageHeader(out: OutputStream) = out.ascii(
        "$UEL@PJL\n" +
            "@PJL SET RAS1200MODE = FALSE\n" +
            "@PJL SET RESOLUTION = ${options.dpi}\n" +
            "@PJL SET ECONOMODE = ${if (options.tonerSave) "ON" else "OFF"}\n" +
            "@PJL SET SOURCETRAY = ${options.tray.pjl}\n" +
            "@PJL SET MEDIATYPE = ${options.mediaType.pjl ?: "PLAIN"}\n" +
            "@PJL SET DENSITY=0\n" +
            "@PJL SET DEVBIASADJUST=0\n" +
            "@PJL SET PAPER = ${options.paper.pjl}\n" +
            "@PJL SET PAGEPROTECT = AUTO\n" +
            "@PJL SET ORIENTATION = PORTRAIT\n" +
            "@PJL ENTER LANGUAGE = PCL\n" +
            "${ESC}E$ESC&l1X$ESC&u${options.dpi}D$ESC*t${options.dpi}R" +
            // The reverse side is always sent for short-edge binding and turned by us if needed.
            if (options.duplex == Duplex.NONE) "$ESC&l0S" else "$ESC&l2S",
    )

    override fun page(out: OutputStream, rows: Rows) {
        val gray = ByteArray(window.width)
        val halftoner = Halftoner(window.width, options.halftone, options.lightness)
        encodeBits(out, window.height, (window.width + 7) / 8) { y, bits ->
            rows.read(y, gray)
            halftoner.convert(gray, bits, y)
        }
    }

    internal fun encodeBits(out: OutputStream, height: Int, lineSize: Int, rows: Rows) {
        if (firstPage) {
            pageHeader(out)
            firstPage = false
        }
        var line = ByteArray(lineSize)
        var reference = ByteArray(lineSize)
        val block = Block(out)
        out.ascii("$ESC*b1030m")
        for (y in 0 until height) {
            rows.read(y, line)
            var encoded = if (y % LINES_PER_BAND == 0) null else HbpLine.encode(line, reference)
            if (encoded == null || !block.fits(encoded.size)) {
                block.flush()
                encoded = HbpLine.encode(line)
            }
            block.add(encoded)
            val swap = line
            line = reference
            reference = swap
        }
        block.flush()
        out.ascii("1030M\u000c")
    }

    private class Block(private val out: OutputStream) {
        private val data = ByteArrayOutputStream(MAX_BLOCK_SIZE)
        private var lines = 0

        fun fits(size: Int) = data.size() + size < MAX_BLOCK_SIZE

        fun add(line: ByteArray) {
            data.write(line)
            lines++
        }

        fun flush() {
            if (lines == 0) return
            out.ascii("${data.size() + 2}w")
            out.write(0)
            out.write(lines)
            data.writeTo(out)
            data.reset()
            lines = 0
        }
    }

    private companion object {
        const val LINES_PER_BAND = 64
        const val MAX_BLOCK_SIZE = 16350
    }
}

internal object HbpLine {
    private const val MAX_EDITS = 254
    private val BLANK = byteArrayOf(-1)

    /** Encodes a line on its own. */
    fun encode(line: ByteArray): ByteArray {
        if (line.all { it == 0.toByte() }) return BLANK
        val out = ByteArrayOutputStream(line.size + 16)
        out.write(1)
        substitute(out, 0, line, 0, line.size)
        return out.toByteArray()
    }

    /** Encodes a line as edits to the line above it. */
    fun encode(line: ByteArray, reference: ByteArray): ByteArray {
        if (line.all { it == 0.toByte() }) return BLANK
        var end = line.size
        while (end > 0 && line[end - 1] == reference[end - 1]) end--

        val out = ByteArrayOutputStream(line.size + 16)
        var edits = 0
        var pos = 0
        while (true) {
            val start = pos
            while (pos < end && line[pos] == reference[pos]) pos++
            if (pos == end) break
            val offset = pos - start
            if (++edits == MAX_EDITS) {
                substitute(out, offset, line, pos, end)
                break
            }
            val length = substituteLength(line, reference, pos, end)
            if (length > 0) {
                substitute(out, offset, line, pos, pos + length)
                pos += length
            } else {
                var stop = pos + 1
                while (stop < end && line[stop] == line[pos]) stop++
                repeat(out, offset, stop - pos, line[pos])
                pos = stop
            }
        }
        return byteArrayOf(edits.toByte()) + out.toByteArray()
    }

    private fun substituteLength(line: ByteArray, reference: ByteArray, first: Int, end: Int): Int {
        var previous = first
        var i = first
        while (i + 1 < end) {
            if (line[i] == reference[i] && line[i + 1] == reference[i + 1]) return i - first
            if (line[i] == line[i + 1] && line[i] == line[previous]) return previous - first
            previous = i
            i++
        }
        return end - first
    }

    private fun overflow(out: ByteArrayOutputStream, value: Int) {
        if (value < 0) return
        repeat(value / 255) { out.write(255) }
        out.write(value % 255)
    }

    private fun substitute(out: ByteArrayOutputStream, offset: Int, line: ByteArray, from: Int, to: Int) {
        val count = to - from - 1
        out.write((min(offset, 15) shl 3) or min(count, 7))
        overflow(out, offset - 15)
        overflow(out, count - 7)
        out.write(line, from, to - from)
    }

    private fun repeat(out: ByteArrayOutputStream, offset: Int, length: Int, value: Byte) {
        val count = length - 2
        out.write(128 or (min(offset, 3) shl 5) or min(count, 31))
        overflow(out, offset - 3)
        overflow(out, count - 31)
        out.write(value.toInt())
    }
}
