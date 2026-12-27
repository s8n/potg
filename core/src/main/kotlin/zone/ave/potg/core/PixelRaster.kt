// SPDX-License-Identifier: GPL-3.0-or-later
package zone.ave.potg.core

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer

/** Shared by Apple raster (URF) and PWG raster, which compress full-page gray or RGB pixels the same way. */
abstract class PixelRasterEncoder(protected val options: PrintOptions, color: Boolean) : PageEncoder {
    final override val channels = if (color) 3 else 1
    final override val window = options.run { RasterWindow(0, 0, paper.widthPx(dpi), paper.heightPx(dpi), dpi) }
    protected var totalPages = 0

    protected abstract fun pageHeader(): ByteArray

    override fun page(out: OutputStream, rows: Rows) {
        out.write(pageHeader())
        var current = ByteArray(window.width * channels)
        var next = ByteArray(current.size)
        rows.read(0, current)
        var y = 0
        while (y < window.height) {
            var repeats = 1
            var haveNext = false
            while (y + repeats < window.height) {
                rows.read(y + repeats, next)
                if (repeats == 256 || !next.contentEquals(current)) {
                    haveNext = true
                    break
                }
                repeats++
            }
            out.write(repeats - 1)
            out.write(compress(current))
            y += repeats
            if (haveNext) {
                val swap = current
                current = next
                next = swap
            }
        }
    }

    override fun abortPage(out: OutputStream) = Unit

    private fun compress(row: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(1024)
        val pixels = window.width
        fun same(a: Int, b: Int): Boolean {
            for (c in 0 until channels) if (row[a * channels + c] != row[b * channels + c]) return false
            return true
        }
        var i = 0
        while (i < pixels) {
            var run = 1
            while (run < 128 && i + run < pixels && same(i, i + run)) run++
            if (run > 1 || i + 1 == pixels) {
                out.write(run - 1)
                out.write(row, i * channels, channels)
                i += run
            } else {
                val start = i++
                while (i < pixels && i - start < 128 && !(i + 1 < pixels && same(i, i + 1))) i++
                // A literal of one pixel has no code of its own; it is written as a run of one.
                out.write(if (i - start == 1) 0 else 257 - (i - start))
                out.write(row, start * channels, (i - start) * channels)
            }
        }
        return out.toByteArray()
    }
}

/** Apple raster. [raw] adds the reset sequence that is needed when there is no IPP around the job. */
class UrfEncoder(
    options: PrintOptions,
    color: Boolean,
    override val sheetBack: SheetBack,
    private val raw: Boolean,
) : PixelRasterEncoder(options, color) {
    override fun begin(out: OutputStream, totalPages: Int) {
        this.totalPages = totalPages
        out.ascii("UNIRAST\u0000")
        out.write(ByteBuffer.allocate(4).putInt(totalPages).array())
    }

    override fun pageHeader(): ByteArray {
        val header = ByteBuffer.allocate(32)
        header.put((channels * 8).toByte())
        header.put(if (channels == 3) 1 else 0) // sRGB or gray
        header.put(
            when (options.duplex) {
                Duplex.NONE -> 1
                Duplex.SHORT_EDGE -> 2
                Duplex.LONG_EDGE -> 3
            },
        )
        header.put(4) // normal quality
        header.putInt(12, window.width)
        header.putInt(16, window.height)
        header.putInt(20, options.dpi)
        return header.array()
    }

    override fun end(out: OutputStream) {
        if (raw) out.ascii(UEL)
    }
}

/** PWG raster, PWG 5102.4. */
class PwgEncoder(options: PrintOptions, color: Boolean, override val sheetBack: SheetBack) :
    PixelRasterEncoder(options, color) {
    private var page = 0

    override fun begin(out: OutputStream, totalPages: Int) {
        this.totalPages = totalPages
        out.ascii("RaS2")
    }

    override fun pageHeader(): ByteArray {
        val flip = if (page++ % 2 == 1) sheetBack.flip(options.duplex) else Flip.NONE
        val header = ByteBuffer.allocate(1796)
        fun text(offset: Int, value: String) = value.toByteArray(Charsets.US_ASCII).copyInto(header.array(), offset)
        text(0, "PwgRaster")
        header.putInt(272, if (options.duplex == Duplex.NONE) 0 else 1)
        header.putInt(276, options.dpi)
        header.putInt(280, options.dpi)
        header.putInt(340, 1) // copies
        header.putInt(352, options.paper.widthPt.toInt())
        header.putInt(356, options.paper.heightPt.toInt())
        header.putInt(368, if (options.duplex == Duplex.SHORT_EDGE) 1 else 0)
        header.putInt(372, window.width)
        header.putInt(376, window.height)
        header.putInt(384, 8)
        header.putInt(388, 8 * channels)
        header.putInt(392, window.width * channels)
        header.putInt(400, if (channels == 3) 19 else 18) // sRGB or sGray
        header.putInt(420, channels)
        header.putInt(452, totalPages)
        header.putInt(456, if (flip.x) -1 else 1)
        header.putInt(460, if (flip.y) -1 else 1)
        text(1732, options.paper.pwg)
        return header.array()
    }

    override fun end(out: OutputStream) = Unit
}
