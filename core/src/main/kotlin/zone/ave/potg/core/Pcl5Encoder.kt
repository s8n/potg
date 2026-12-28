// SPDX-License-Identifier: GPL-3.0-or-later
package zone.ave.potg.core

import java.io.ByteArrayOutputStream
import java.io.OutputStream

/** Monochrome PCL 5 raster graphics with PackBits compression. */
class Pcl5Encoder(private val options: PrintOptions) : PageEncoder {
    // PCL puts x = 0 slightly inside the page: 71/300 inch on ISO sizes and 75/300 on US ones.
    private val inset = (if (options.paper.pwg.startsWith("na_")) 75 else 71) * options.dpi / 300

    override val window = options.run {
        RasterWindow(inset, 0, (paper.widthPx(dpi) - 2 * inset) / 8 * 8, paper.heightPx(dpi), dpi)
    }

    // With the binding edge set, a PCL printer turns the reverse side itself.
    override val sheetBack = SheetBack.NORMAL

    override fun begin(out: OutputStream, totalPages: Int) {
        val sides = when (options.duplex) {
            Duplex.NONE -> 0
            Duplex.LONG_EDGE -> 1
            Duplex.SHORT_EDGE -> 2
        }
        val source = when (options.tray) {
            Tray.AUTO -> 7
            Tray.TRAY1 -> 1
            Tray.TRAY2 -> 4
            Tray.TRAY3 -> 5
            Tray.MULTIPURPOSE -> 8
            Tray.MANUAL -> 2
        }
        val type = when (options.mediaType) {
            MediaType.PLAIN -> ""
            MediaType.LABELS, MediaType.TRANSPARENCY, MediaType.BOND, MediaType.RECYCLED, MediaType.ENVELOPE ->
                "$ESC&n${options.mediaType.label.length + 1}Wd${options.mediaType.label}"
            else -> ""
        }
        out.ascii(
            "$UEL@PJL\r\n@PJL JOB NAME=\"${pjlJobName(options.jobName)}\"\r\n" +
                "@PJL SET RESOLUTION=${options.dpi}\r\n" +
                "@PJL SET ECONOMODE=${if (options.tonerSave) "ON" else "OFF"}\r\n" +
                "@PJL ENTER LANGUAGE=PCL\r\n" +
                "${ESC}E$ESC&l${options.paper.pcl}A$ESC&l${source}H$type$ESC&l0O$ESC&l0E$ESC&l0L$ESC&l1X$ESC&l${sides}S" +
                "$ESC&u${options.dpi}D$ESC*t${options.dpi}R",
        )
    }

    override fun page(out: OutputStream, rows: Rows) {
        val gray = ByteArray(window.width)
        val bits = ByteArray(window.width / 8)
        val halftoner = Halftoner(window.width, options.halftone, options.lightness)
        out.ascii("$ESC*p0x0Y$ESC*r0F$ESC*r${window.width}S$ESC*r1A$ESC*b2M")
        var blank = 0
        for (y in 0 until window.height) {
            rows.read(y, gray)
            halftoner.convert(gray, bits, y)
            val used = bits.indexOfLast { it != 0.toByte() } + 1
            if (used == 0) {
                blank++
                continue
            }
            if (blank > 0) out.ascii("$ESC*b${blank}Y")
            blank = 0
            val packed = packBits(bits, used)
            out.ascii("$ESC*b${packed.size}W")
            out.write(packed)
        }
        out.ascii("$ESC*rC\u000c")
    }

    override fun end(out: OutputStream) = out.ascii("${ESC}E$UEL@PJL\r\n@PJL EOJ\r\n$UEL")

    override fun abortPage(out: OutputStream) = out.ascii("$ESC*rC\u000c")
}

internal fun packBits(data: ByteArray, length: Int): ByteArray {
    val out = ByteArrayOutputStream(length + length / 128 + 1)
    var i = 0
    while (i < length) {
        var run = 1
        while (run < 128 && i + run < length && data[i + run] == data[i]) run++
        if (run > 1) {
            out.write(257 - run)
            out.write(data[i].toInt())
            i += run
        } else {
            val start = i++
            while (i < length && i - start < 128 && !(i + 1 < length && data[i] == data[i + 1])) i++
            out.write(i - start - 1)
            out.write(data, start, i - start)
        }
    }
    return out.toByteArray()
}
