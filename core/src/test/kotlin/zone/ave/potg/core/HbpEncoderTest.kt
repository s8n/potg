// SPDX-License-Identifier: GPL-3.0-or-later
package zone.ave.potg.core

import org.junit.Assert.*
import org.junit.Test

import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream

class HbpEncoderTest {
    /** The same generator as in src/test/brlaser/golden.cc. */
    private fun pattern(kind: Int, width: Int): Rows {
        var seed = kind + 1
        val previous = ByteArray(width)
        return Rows { y, row ->
            for (x in 0 until width) {
                seed = seed * 1103515245 + 12345
                val r = (seed ushr 16) and 0x7fff
                val p = previous[x].toInt()
                row[x] = when (kind) {
                    0 -> r
                    1 -> if (r % 16 == 0) r shr 4 else p
                    2 -> if ((y / 20) % 3 == 0) 0 else ((x / 40 + y / 8) % 3) * 85
                    else -> if (x % 4 == 0) p + 1 else p
                }.toByte()
            }
            row.copyInto(previous)
        }
    }

    @Test
    fun `writes the same bytes as brlaser`() {
        val golden = GZIPInputStream(javaClass.getResourceAsStream("/hbp-golden.bin.gz")!!).readBytes()
        val out = ByteArrayOutputStream()
        val encoder = HbpEncoder(PrintOptions(duplex = Duplex.LONG_EDGE, jobName = "gol\"den"))
        encoder.begin(out, 4)
        val sizes = listOf(60 to 130, 604 to 150, 604 to 300, 1240 to 70)
        sizes.forEachIndexed { kind, (width, height) -> encoder.encodeBits(out, height, width, pattern(kind, width)) }
        encoder.end(out)
        assertArrayEquals(golden, out.toByteArray())
    }

    @Test
    fun `a cancelled job is closed`() {
        val out = ByteArrayOutputStream()
        var rows = 0
        val source = PageSource { _, _, _, _ -> Rows { _, row -> row.fill(0); rows++ } }
        assertThrows(PrintCancelled::class.java) {
            RasterJob.write(out, HbpEncoder(PrintOptions()), source, listOf(0), PrintOptions(), { rows >= 100 })
        }
        val text = out.toString("ISO-8859-1")
        assertTrue(text.endsWith("1030M\u000c$UEL@PJL\n@PJL EOJ NAME=\"potg\"\n$UEL\n"))
    }
}
