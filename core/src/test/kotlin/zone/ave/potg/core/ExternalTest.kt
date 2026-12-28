// SPDX-License-Identifier: GPL-3.0-or-later
package zone.ave.potg.core

import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream

/** Needs the drivers built for this computer; see "Testing" in README.md. */
class ExternalTest {
    private val directory = System.getenv("POTG_DRIVERS")
    private val data = File("../app/src/main/assets/gutenprint").absolutePath
    private val drivers = Drivers.load(
        File("../app/src/main/assets/foo2zjs.tsv").readText(),
        File("../app/src/main/assets/escpr.tsv").readText(),
        File("../app/src/main/assets/hplip.tsv").readText(),
        File("../app/src/main/assets/gutenprint.tsv").readText(),
    )

    @Before
    fun needsDrivers() = assumeTrue("POTG_DRIVERS is not set", directory != null)

    private fun program(name: String) = Program("$directory/lib$name.so", mapOf("STP_DATA_PATH" to data))

    private fun encoder(name: String, options: PrintOptions, driver: Driver? = null): PageEncoder {
        val model = drivers.models.first { it.name == name && (driver == null || it.driver == driver) }
        if (model.driver == Driver.GUTENPRINT) return GutenprintEncoder(options, model, program("gutenprint_filter"))
        if (model.driver == Driver.HPLIP) return HplipEncoder(options, drivers.hplip.features(model), program("hpcups_filter"))
        val job = drivers.foo2zjs(options, model)
        return Foo2zjsEncoder(options, job, program(job.program))
    }

    private val page = PageSource { _, window, _, channels ->
        Rows { y, row ->
            for (i in row.indices) row[i] = if (y in 1000..2000 && i / channels in 1000..2000) (i % 256).toByte() else -1
        }
    }

    private fun print(name: String, options: PrintOptions, out: OutputStream = ByteArrayOutputStream(), cancelled: () -> Boolean = { false }) =
        out.also { RasterJob.write(it, encoder(name, options), page, listOf(0, 1), options, cancelled) }

    @Test
    fun `every foo2zjs program prints`() {
        for (name in listOf("HP LaserJet Pro P1102", "HP LaserJet P1505n", "Samsung ML-1670", "Oki C3400", "Ricoh SP 112", "Lexmark C500", "Dell 1355", "HP Color LaserJet 2600n", "Oki C110")) {
            assertTrue(name, (print(name, PrintOptions()) as ByteArrayOutputStream).size() > 10_000)
        }
    }

    @Test
    fun `gutenprint prints on several families`() {
        for (name in listOf("Epson Stylus Photo R300", "Canon PIXMA iP4000", "HP LaserJet 4", "HP DeskJet 895C")) {
            for (color in listOf(false, true)) {
                val out = print(name, PrintOptions(dpi = 300, color = color)) as ByteArrayOutputStream
                assertTrue("$name $color", out.size() > 10_000)
            }
        }
    }

    @Test
    fun `every kind of HP printer prints`() {
        // One model of each class, with every kind of output it has.
        val kinds = drivers.hplip.models.distinctBy { drivers.hplip.features(it) }
        assertTrue(kinds.size > 50)
        kinds.parallelStream().forEach { model ->
            val features = drivers.hplip.features(model)
            val paper = if (features.area(Paper.A4, false) != null) Paper.A4 else Paper.LETTER
            for (options in listOfNotNull(
                PrintOptions(paper), PrintOptions(paper, dpi = 300, color = true),
                PrintOptions(paper, duplex = Duplex.LONG_EDGE).takeIf { features.area(paper, true) != null },
                PrintOptions(paper, color = true, mediaType = MediaType.GLOSSY_PHOTO).takeIf { MediaType.GLOSSY_PHOTO in drivers.hplip.mediaTypes(model) },
            )) {
                val out = ByteArrayOutputStream()
                RasterJob.write(out, encoder(model.name, options, Driver.HPLIP), page, listOf(0), options)
                assertTrue("${model.name} $options", out.size() > 5_000)
            }
        }
    }

    /** Undoes the PackBits lines of a laser, which are the simplest of HP's languages. */
    @Test
    fun `an HP laser gets the page that was sent`() {
        val model = drivers.hplip.models.first { drivers.hplip.features(it).language == "ljmono" }
        val encoder = encoder(model.name, PrintOptions(), Driver.HPLIP)
        val window = encoder.window
        val out = ByteArrayOutputStream()
        RasterJob.write(out, encoder, page, listOf(0), PrintOptions())
        val data = out.toString("ISO-8859-1")

        val lines = ArrayList<ByteArray>()
        val command = Regex("\u001b\\*b(\\d+)([MWY])")
        var at = data.indexOf("\u001b*r1A")
        while (true) {
            val m = command.find(data, at) ?: break
            val n = m.groupValues[1].toInt()
            at = m.range.last + 1
            when (m.groupValues[2]) {
                "Y" -> repeat(n) { lines += ByteArray(window.width / 8) }
                "W" -> {
                    val packed = data.substring(at, at + n).toByteArray(Charsets.ISO_8859_1)
                    at += n
                    val line = ByteArrayOutputStream()
                    var i = 0
                    while (i < packed.size) {
                        val c = packed[i++].toInt()
                        if (c >= 0) repeat(c + 1) { line.write(packed[i++].toInt()) }
                        else if (c != -128) packed[i++].let { b -> repeat(1 - c) { line.write(b.toInt()) } }
                    }
                    lines += line.toByteArray().copyOf(window.width / 8)
                }
            }
        }
        val gray = ByteArray(window.width)
        val bits = ByteArray(window.width / 8)
        val halftoner = Halftoner(window.width, Halftone.DIFFUSION)
        val rows = page.open(0, window, Flip.NONE, 1)
        for (y in 0 until window.height) {
            rows.read(y, gray)
            halftoner.convert(gray, bits, y)
            // The driver marks the first line, as some lasers do not skip empty ones before it.
            if (y > 0) assertArrayEquals("line $y", bits, lines.getOrElse(y) { ByteArray(bits.size) })
        }
    }

    @Test
    fun `cancelling ends the job cleanly`() {
        for (name in listOf("HP LaserJet Pro P1102", "Epson Stylus Photo R300")) {
            var polls = 0
            val out = ByteArrayOutputStream()
            assertThrows(PrintCancelled::class.java) { print(name, PrintOptions(dpi = 300), out) { ++polls > 1500 } }
            assertTrue(out.size() > 100)
        }
    }

    @Test
    fun `errors on either side are reported`() {
        val broken = object : OutputStream() {
            override fun write(b: Int) = throw IOException("cable fell out")
        }
        for (name in listOf("HP LaserJet Pro P1102", "Epson Stylus Photo R300")) {
            val e = assertThrows(IOException::class.java) { print(name, PrintOptions(dpi = 300), broken) }
            assertEquals("cable fell out", e.message)
        }
        val e = assertThrows(IOException::class.java) { print("Epson Stylus Photo R300", PrintOptions(tray = Tray.TRAY3)) }
        assertTrue(e.message!!.contains("Tray 3"))
    }
}
