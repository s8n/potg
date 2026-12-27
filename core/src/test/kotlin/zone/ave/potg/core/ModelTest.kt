// SPDX-License-Identifier: GPL-3.0-or-later
package zone.ave.potg.core

import org.junit.Assert.*
import org.junit.Test

class ModelTest {
    private val brother = DeviceId.parse(
        "MFG:Brother;CMD:PJL,HBP,URF;MDL:MFC-L2800DW;CLS:PRINTER;CID:Brother Laser Type1;" +
            "URF:W8,CP1,IS4-1,MT1-3-4-5-8,OB10,PQ3-4-5,RS300-600-1200,V1.5,DM1;",
    )

    @Test
    fun `reads the MFC-L2800DW device ID`() {
        assertEquals("Brother", brother.make)
        assertEquals("MFC-L2800DW", brother.model)
        assertEquals(listOf("PJL", "HBP", "URF"), brother.commands)
        val urf = UrfCapabilities(brother.urf)
        assertEquals(listOf(300, 600, 1200), urf.resolutions)
        assertEquals(SheetBack.NORMAL, urf.sheetBack)
        assertTrue(urf.duplex && urf.gray && !urf.color)
        assertEquals(listOf(Driver.HBP, Driver.URF), Drivers.candidates(brother, hasRaw = true, hasIpp = false))
        assertEquals(listOf(Driver.HBP, Driver.IPP, Driver.URF), Drivers.candidates(brother, hasRaw = true, hasIpp = true))
    }

    @Test
    fun `tolerates sloppy device IDs`() {
        val id = DeviceId.parse("\n mfg: HP ;\r\nCOMMAND SET:PCL5e, PJL;MODEL:X;junk;")
        assertEquals("HP", id.make)
        assertEquals("X", id.model)
        assertEquals(listOf(Driver.PCL5), Drivers.candidates(id, hasRaw = true, hasIpp = false))
        assertEquals("MFG:a;", DeviceId.textFromReply("\u0000\u0008MFG:a;\u0000\u0000".toByteArray(), 10))
        assertNull(DeviceId.textFromReply(ByteArray(2), 2))
        assertEquals(emptyList<Driver>(), Drivers.candidates(null, hasRaw = true, hasIpp = false))
    }

    @Test
    fun `picks resolutions`() {
        assertEquals(600, pickResolution(600, listOf(300, 600, 1200)))
        assertEquals(300, pickResolution(600, listOf(300, 1200)))
        assertEquals(1200, pickResolution(600, listOf(1200)))
        assertEquals(600, pickResolution(600, emptyList()))
    }

    @Test
    fun `parses page ranges`() {
        assertEquals(listOf(0, 1, 2), parsePageRange("", 3))
        assertEquals(listOf(0, 1, 4, 7, 8, 9), parsePageRange("1-2, 5, 8-", 10))
        for (bad in listOf("0", "4", "3-1", "x", "1-2-3", "1,", "-2")) assertNull(bad, parsePageRange(bad, 3))
    }

    @Test
    fun `halftones keep pure black and white`() {
        for (mode in Halftone.entries) {
            val tone = Halftoner(64, mode)
            val bits = ByteArray(8)
            val gray = ByteArray(64) { if (it < 32) 0 else -1 }
            for (y in 0..20) {
                tone.convert(gray, bits, y)
                assertArrayEquals(byteArrayOf(-1, -1, -1, -1, 0, 0, 0, 0), bits)
            }
        }
    }

    @Test
    fun `halftones have the right density`() {
        for (mode in Halftone.entries) for (level in listOf(32, 128, 200)) {
            val tone = Halftoner(256, mode)
            val bits = ByteArray(32)
            val gray = ByteArray(256) { level.toByte() }
            var black = 0
            for (y in 0 until 256) {
                tone.convert(gray, bits, y)
                black += bits.sumOf { Integer.bitCount(it.toInt() and 255) }
            }
            assertEquals("$mode $level", 1 - level / 255.0, black / 65536.0, 0.02)
        }
    }

    @Test
    fun `duplex copies start on a new sheet`() {
        val opened = mutableListOf<Pair<Int, Flip>>()
        val source = PageSource { page, _, flip, _ -> opened += page to flip; Rows { _, row -> row.fill(-1) } }
        val options = PrintOptions(duplex = Duplex.LONG_EDGE, copies = 2, dpi = 300, paper = Paper.A6)
        var total = 0
        RasterJob.write(java.io.ByteArrayOutputStream(), HbpEncoder(options), source, listOf(0, 1, 2), options) { _, t -> total = t }
        assertEquals(8, total)
        val one = listOf(0 to Flip.NONE, 1 to Flip.ROTATE_180, 2 to Flip.NONE)
        assertEquals(one + one, opened)
    }
}
