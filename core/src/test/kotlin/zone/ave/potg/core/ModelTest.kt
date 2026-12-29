// SPDX-License-Identifier: GPL-3.0-or-later
package zone.ave.potg.core

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class ModelTest {
    private val drivers = Drivers.load(
        File("../app/src/main/assets/foo2zjs.tsv").readText(),
        File("../app/src/main/assets/escpr.tsv").readText(),
        File("../app/src/main/assets/hplip.tsv").readText(),
        File("../app/src/main/assets/gutenprint.tsv").readText(),
    )

    private fun candidates(id: DeviceId?, hasRaw: Boolean, hasIpp: Boolean) = drivers.candidates(id, hasRaw, hasIpp).map { it.driver }

    private fun first(id: String) = drivers.candidates(DeviceId.parse(id), hasRaw = true, hasIpp = false).firstOrNull()

    @Test
    fun `finds older printers by what they report`() {
        fun model(id: String) = first(id)?.model?.name
        assertEquals("HP LaserJet Pro P1102", model("MFG:Hewlett-Packard;MDL:HP LaserJet Professional P1102;CMD:ZJS,PJL,ACL,HTTP;"))
        assertEquals("Samsung ML-1670", model("MFG:Samsung;MDL:ML-1670 Series;CMD:SPLC;"))
        assertEquals("Epson Stylus Photo R300", model("MFG:EPSON;CMD:ESCPL2,BDC,D4,D4PX;MDL:Stylus Photo R300;CLS:PRINTER;"))
        assertEquals("Epson ET-2750", model("MFG:EPSON;CMD:ESCPL2,BDC,D4,D4PX,ESCPR7,END4,GENEP,URF;MDL:ET-2750 Series;CLS:PRINTER;"))
        assertEquals(EscprTable.GENERIC, first("MFG:EPSON;CMD:ESCPL2,BDC,D4,D4PX,ESCPR7;MDL:ET-9999 Series;")!!.model)
        assertEquals("Canon LBP2900", model("MFG:Canon;MDL:LBP2900;CMD:CAPT;VER:1.0;CLS:PRINTER;DES:Canon LBP2900"))
        assertEquals("Canon LBP6000", model("MFG:Canon;MDL:LBP6000/LBP6018;CMD:CAPT;CLS:PRINTER;"))
        assertEquals("Canon PIXMA iP4000", model("MFG:Canon;CMD:BJL,BJRaster3,BSCCe;MDL:iP4000;CLS:PRINTER;"))
        assertEquals("HP Officejet 4630 Series", model("MFG:HP;MDL:Officejet 4630 series;CMD:PCL3GUI,PJL,Automatic,JPEG;CLS:PRINTER;"))
        assertEquals("HP LaserJet 4", model("MFG:HP;MDL:LaserJet 4;CMD:PCL;"))
        assertNull(model("MFG:Acme;MDL:Unknown 1;CMD:ACME;"))
        assertTrue(first("MFG:HP;MDL:HP LaserJet P1005;CMD:ACL;")!!.model!!.needsFirmware)
        assertEquals(Driver.POSTSCRIPT, first("MFG:Acme;MDL:PS 1;CMD:PJL,POSTSCRIPT;")!!.driver)
    }

    @Test
    fun `driver choices survive being stored`() {
        for (id in listOf("MFG:Brother;CMD:HBP;", "MFG:Samsung;MDL:CLP-310 Series;", "MFG:EPSON;MDL:Stylus Photo R300;", "MFG:HP;MDL:deskjet 3810;")) {
            val choice = first(id)!!
            assertEquals(choice, drivers.restore(choice.key))
            assertTrue(Tray.AUTO in drivers.trays(choice) && MediaType.PLAIN in drivers.mediaTypes(choice))
        }
        for (bad in listOf(null, "", "NOPE", "GUTENPRINT/nope", "GUTENPRINT")) assertNull(drivers.restore(bad))
        assertEquals(drivers.models.size, drivers.models.map { DriverChoice(it.driver, it).key }.toSet().size)
    }

    @Test
    fun `foo2zjs jobs are complete`() {
        for (model in drivers.models.filter { it.driver == Driver.FOO2ZJS }) {
            for (tray in drivers.trays(DriverChoice(model.driver, model))) {
                for (type in drivers.mediaTypes(DriverChoice(model.driver, model))) {
                    val job = drivers.foo2zjs(PrintOptions(tray = tray, mediaType = type), model)
                    assertFalse("$model", job.arguments.any { it.contains('{') || it.isEmpty() })
                }
            }
        }
    }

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
        assertEquals(listOf(Driver.HBP, Driver.URF), candidates(brother, hasRaw = true, hasIpp = false))
        assertEquals(listOf(Driver.HBP, Driver.IPP, Driver.URF), candidates(brother, hasRaw = true, hasIpp = true))
    }

    @Test
    fun `tolerates sloppy device IDs`() {
        val id = DeviceId.parse("\n mfg: HP ;\r\nCOMMAND SET:PCL5e, PJL;MODEL:X;junk;")
        assertEquals("HP", id.make)
        assertEquals("X", id.model)
        assertEquals(listOf(Driver.PCL5), candidates(id, hasRaw = true, hasIpp = false))
        assertEquals("MFG:a;", DeviceId.textFromReply("\u0000\u0008MFG:a;\u0000\u0000".toByteArray(), 10))
        assertNull(DeviceId.textFromReply(ByteArray(2), 2))
        assertEquals(emptyList<Driver>(), candidates(null, hasRaw = true, hasIpp = false))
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
        assertEquals(listOf(0, 2, 4), parsePageRange("odd", 5))
        assertEquals(listOf(1, 3), parsePageRange("even", 5))
        assertNull(parsePageRange("even", 1))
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
            assertEquals("$mode $level", 1 - Halftoner.tones(mode, 0)[level] / 255.0, black / 65536.0, 0.02)
        }
    }

    @Test
    fun `knows which printers have no color`() {
        fun color(id: String) = DeviceId.parse(id).let { drivers.hasColor(first(id), it.urf) }
        assertFalse(color("MFG:Brother;CMD:HBP;"))
        assertFalse(color("MFG:Canon;MDL:LBP2900;CMD:CAPT;"))
        assertTrue(color("MFG:EPSON;CMD:ESCPL2,BDC,D4,D4PX,ESCPR7,END4,GENEP,URF;MDL:ET-2750 Series;CLS:PRINTER;"))
        assertTrue(drivers.hasColor(null, null))
        assertTrue(drivers.hasColor(DriverChoice(Driver.IPP), null))
        assertTrue(drivers.hasColor(DriverChoice(Driver.IPP), "W8,SRGB24,RS600"))
        assertFalse(drivers.hasColor(DriverChoice(Driver.IPP), "W8,RS600"))
    }

    @Test
    fun `only HBP starts with lighter grays`() {
        for (driver in Driver.entries) assertEquals(if (driver == Driver.HBP) 2 else 0, drivers.defaultLightness(DriverChoice(driver)))
        assertEquals(0, drivers.defaultLightness(null))
    }

    @Test
    fun `samples print with their own gray settings`() {
        val width = 128
        val page = Rows { y, row -> for (x in row.indices) row[x] = (x * 2 + y).coerceAtMost(255).toByte() }
        val sample = DotSample(24, 8, 51, 32, Halftone.DOTS, -3)
        val sampled = SampledRows(page, listOf(sample))
        val job = Halftoner(width, Halftone.DIFFUSION, 4)
        val alone = Halftoner(sample.width, sample.mode, sample.lightness)
        val gray = ByteArray(width)
        val plain = ByteArray(width)
        val bits = ByteArray(width / 8)
        val expected = ByteArray((sample.width + 7) / 8)
        fun ByteArray.bit(x: Int) = this[x shr 3].toInt() shr (7 - (x and 7)) and 1
        for (y in 0 until 48) {
            sampled.read(y, gray)
            page.read(y, plain)
            job.convert(gray, bits, y)
            val inside = y in 8 until 40
            if (inside) {
                alone.convert(plain.copyOfRange(24, 75), expected, y)
                for (x in 0 until sample.width) assertEquals("$x,$y", expected.bit(x), bits.bit(24 + x))
            }
            for (x in 0 until width) if (!inside || x !in 24 until 75) assertEquals(plain[x], gray[x])
        }
    }

    @Test
    fun `gray correction keeps the ends and the order`() {
        for (mode in Halftone.entries) {
            val all = (-Halftoner.MAX_LIGHTNESS..Halftoner.MAX_LIGHTNESS).map { Halftoner.tones(mode, it) }
            for (tones in all) {
                assertEquals(0, tones[0])
                assertEquals(255, tones[255])
                assertTrue(tones.all { it in 0..255 })
                assertTrue((1..255).all { tones[it] >= tones[it - 1] })
            }
            // Each step is lighter than the one before, and without a choice grays are lightened.
            assertTrue(all.zipWithNext().all { (darker, lighter) -> lighter[128] > darker[128] })
            assertTrue(Halftoner.tones(mode, 0)[128] > 140)
        }
        assertTrue(Halftoner.tones(Halftone.DIFFUSION, 0)[128] > Halftoner.tones(Halftone.DOTS, 0)[128])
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

    @Test
    fun `knows gray printers`() {
        for (text in listOf("W8,SRGB24,RS300", "W8-16,SRGB24,RS300", "")) assertTrue(text, UrfCapabilities(text).gray)
        assertFalse(UrfCapabilities("SRGB24,RS300").gray)
    }
}
