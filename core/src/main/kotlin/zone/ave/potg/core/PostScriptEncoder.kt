// SPDX-License-Identifier: GPL-3.0-or-later
package zone.ave.potg.core

import java.io.OutputStream
import kotlin.math.roundToInt

/** PostScript Level 2 with each page as one image. */
class PostScriptEncoder(private val options: PrintOptions, color: Boolean) : PageEncoder {
    override val channels = if (color) 3 else 1
    override val window = options.run { RasterWindow(0, 0, paper.widthPx(dpi), paper.heightPx(dpi), dpi) }
    override val sheetBack = SheetBack.NORMAL
    private var page = 0
    private var rowsLeft = 0

    override fun begin(out: OutputStream, totalPages: Int) {
        val duplex = options.duplex != Duplex.NONE
        val width = options.paper.widthPt.roundToInt()
        val height = options.paper.heightPt.roundToInt()
        out.ascii(
            "$UEL@PJL\r\n@PJL JOB NAME=\"${pjlJobName(options.jobName)}\"\r\n@PJL ENTER LANGUAGE=POSTSCRIPT\r\n" +
                "%!PS-Adobe-3.0\n%%LanguageLevel: 2\n%%Pages: $totalPages\n%%EndComments\n" +
                // Printers may refuse settings they do not have, so each is tried on its own.
                "mark { << /PageSize [$width $height] >> setpagedevice } stopped cleartomark\n" +
                "mark { << /Duplex $duplex /Tumble ${options.duplex == Duplex.SHORT_EDGE} >> setpagedevice } stopped cleartomark\n" +
                if (options.tray == Tray.MANUAL) "mark { << /ManualFeed true >> setpagedevice } stopped cleartomark\n" else "",
        )
    }

    override fun page(out: OutputStream, rows: Rows) {
        page++
        val w = window
        out.ascii(
            "%%Page: $page $page\nsave\n${options.paper.widthPt} ${options.paper.heightPt} scale\n" +
                "/Device${if (channels == 3) "RGB" else "Gray"} setcolorspace\n" +
                "/data currentfile /ASCII85Decode filter /RunLengthDecode filter def\n" +
                "<< /ImageType 1 /Width ${w.width} /Height ${w.height} /BitsPerComponent 8\n" +
                "/ImageMatrix [${w.width} 0 0 -${w.height} 0 ${w.height}]\n" +
                "/Decode [${"0 1 ".repeat(channels)}] /DataSource data >> image\n",
        )
        val row = ByteArray(w.width * channels)
        val text = Ascii85(out)
        rowsLeft = w.height
        for (y in 0 until w.height) {
            // If this throws, abortPage() fills in the rest.
            pending = text
            rows.read(y, row)
            text.write(packBits(row, row.size))
            rowsLeft--
        }
        finishPage(out, text)
    }

    private var pending: Ascii85? = null

    private fun finishPage(out: OutputStream, text: Ascii85) {
        text.write(byteArrayOf(-128)) // end of run-length data
        text.finish()
        out.ascii("\nrestore\nshowpage\n")
    }

    override fun abortPage(out: OutputStream) {
        val text = pending ?: return
        val white = packBits(ByteArray(window.width * channels) { -1 }, window.width * channels)
        repeat(rowsLeft) { text.write(white) }
        finishPage(out, text)
    }

    override fun end(out: OutputStream) = out.ascii("%%EOF\n$UEL@PJL\r\n@PJL EOJ\r\n$UEL")

    /** Plain text gets through every kind of connection, unlike binary data. */
    private class Ascii85(private val out: OutputStream) {
        private var group = 0L
        private var count = 0
        private val line = ByteArray(80)
        private var used = 0

        fun write(data: ByteArray) {
            for (b in data) {
                group = (group shl 8) or (b.toLong() and 255)
                if (++count == 4) {
                    if (group == 0L) put('z'.code) else digits(5)
                    group = 0
                    count = 0
                }
            }
        }

        private fun digits(n: Int) {
            var divisor = 85L * 85 * 85 * 85
            repeat(n) {
                put((group / divisor % 85).toInt() + 33)
                divisor /= 85
            }
        }

        private fun put(c: Int) {
            line[used++] = c.toByte()
            // A line must not start with %, which some spoolers would take for a comment.
            if (used == line.size - 1) newLine()
        }

        private fun newLine() {
            line[used++] = '\n'.code.toByte()
            out.write(line, 0, used)
            used = 0
            line[used++] = ' '.code.toByte()
        }

        fun finish() {
            if (count > 0) {
                group = group shl (8 * (4 - count))
                digits(count + 1)
            }
            out.write(line, 0, used)
            used = 0
            out.ascii("~>")
        }
    }
}
