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
        File("../app/src/main/assets/gutenprint.tsv").readText(),
    )

    @Before
    fun needsDrivers() = assumeTrue("POTG_DRIVERS is not set", directory != null)

    private fun program(name: String) = Program("$directory/lib$name.so", mapOf("STP_DATA_PATH" to data))

    private fun encoder(name: String, options: PrintOptions): PageEncoder {
        val model = drivers.models.first { it.name == name }
        if (model.driver == Driver.GUTENPRINT) return GutenprintEncoder(options, model, program("gutenprint_filter"))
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
