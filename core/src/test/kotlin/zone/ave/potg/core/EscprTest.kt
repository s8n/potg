// SPDX-License-Identifier: GPL-3.0-or-later
package zone.ave.potg.core

import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.IOException

class EscprTest {
    private val table = EscprTable(File("../app/src/main/assets/escpr.tsv").readText())

    private fun model(name: String) = table.models.first { it.name == name }

    private fun features(name: String) = table.features(model(name))

    /** Page 0 is a mix of runs and noise, page 1 is empty, and page 2 is noise only. */
    private fun pixel(page: Int, x: Int, y: Int, channel: Int): Byte {
        if (page == 1 || y % 7 == 3 || y > 900) return -1
        val seed = if (page == 0 && x / 40 % 2 == 0) x / 160 else x
        val mixed = (seed * 31 + y * 7 + channel) * -0x61c88647
        return (mixed xor (mixed ushr 15)).toByte()
    }

    private val source = PageSource { page, _, _, channels ->
        Rows { y, row -> for (i in row.indices) row[i] = pixel(page, i / channels, y, i % channels) }
    }

    private fun print(options: PrintOptions, features: EscprTable.Features, pages: List<Int>): ByteArray {
        val out = ByteArrayOutputStream()
        RasterJob.write(out, EscprEncoder(options, features), source, pages, options)
        return out.toByteArray()
    }

    /** Splits a job into the names and parameters of its ESC/P-R commands. */
    private fun commands(job: ByteArray): List<Pair<String, ByteArray>> {
        val start = String(job, Charsets.ISO_8859_1).indexOf("ESCPR\u001b") + 5
        val input = DataInputStream(ByteArrayInputStream(job, start, job.size - start))
        return buildList {
            while (true) {
                assertEquals(0x1b, input.read())
                input.read()
                val size = Integer.reverseBytes(input.readInt())
                val name = String(ByteArray(4).also(input::readFully))
                add(name to ByteArray(size).also(input::readFully))
                if (name == "endj") return@buildList
            }
        }
    }

    private fun unpack(line: ByteArray, width: Int): ByteArray {
        val size = (line[5].toInt() and 255 shl 8) or (line[6].toInt() and 255)
        assertEquals(size, line.size - 7)
        if (line[4].toInt() == 0) return line.copyOfRange(7, line.size)
        val out = ByteArrayOutputStream()
        var i = 7
        while (i < line.size) {
            val count = line[i++].toInt()
            if (count < 0) {
                repeat(1 - count) { out.write(line, i, 3) }
                i += 3
            } else {
                out.write(line, i, 3 * (count + 1))
                i += 3 * (count + 1)
            }
        }
        assertEquals(3 * width, out.size())
        return out.toByteArray()
    }

    @Test
    fun `lines come out as they went in`() {
        val job = commands(print(PrintOptions(color = true), features("Epson ET-2750"), listOf(0, 1, 2)))
        assertEquals(listOf("setq", "seti", "setj"), job.take(3).map { it.first })
        assertEquals(listOf(2, 1, 0), job.filter { it.first == "setn" }.map { it.second.single().toInt() })
        var page = -1
        var lines = 0
        for ((name, data) in job) {
            if (name == "sttp") page++
            if (name != "dsnd") continue
            val y = (data[2].toInt() and 255 shl 8) or (data[3].toInt() and 255)
            val expected = ByteArray(3 * 2892) { pixel(page, it / 3, y, it % 3) }
            assertArrayEquals("page $page line $y", expected, unpack(data, 2892))
            lines++
        }
        assertEquals(2 * (0..900).count { it % 7 != 3 }, lines)
    }

    @Test
    fun `an odd page printed on both sides gets an empty back`() {
        val options = PrintOptions(duplex = Duplex.LONG_EDGE)
        val job = commands(print(options, features("Epson ET-2750"), listOf(0, 1, 2)))
        assertEquals(4, job.count { it.first == "sttp" })
        assertEquals(listOf(1, 0, 1, 0), job.filter { it.first == "endp" }.map { it.second.single().toInt() })
        assertEquals(2, job.first { it.first == "seti" }.second.last().toInt())
    }

    @Test
    fun `offers only what the printer has`() {
        assertThrows(IOException::class.java) { EscprEncoder(PrintOptions(paper = Paper.C5), features("Epson ET-2750")) }
        assertThrows(IOException::class.java) { EscprEncoder(PrintOptions(duplex = Duplex.LONG_EDGE), features("Epson Artisan 1430")) }
        assertEquals(1, EscprEncoder(PrintOptions(color = true), features("Epson M1100")).channels)
        // Every model must be able to print something.
        for (model in table.models) {
            val features = table.features(model)
            assertTrue(model.name, MediaType.PLAIN in table.mediaTypes(model))
            for (paper in features.papers) EscprEncoder(PrintOptions(Paper.valueOf(paper)), features)
            val paper = Paper.valueOf(features.papers.first())
            for (tray in table.trays(model)) EscprEncoder(PrintOptions(paper, tray = tray), features)
            for (type in table.mediaTypes(model)) EscprEncoder(PrintOptions(paper, mediaType = type), features)
        }
    }

    /** Runs only if POTG_ESCPR is the path of the `epson-escpr` program, built from Epson's driver for Linux. */
    @Test
    fun `matches Epson's own driver`() {
        val reference = System.getenv("POTG_ESCPR")
        assumeTrue("POTG_ESCPR is not set", reference != null)
        val pages = listOf(0, 1, 2)
        val names = mapOf(Paper.EXECUTIVE to "EXE", Paper.DL to "EnvDL")
        val full = { dpi: Int ->
            EscprTable.Features(
                dpi, true, true, Paper.entries.map { it.name }.toSet(), setOf("Cassette2", "RearPaperFeed"),
                mapOf("PLAIN" to "dnh", "PMPHOTO" to "dnh", "ENV" to "n"),
            )
        }
        val cases = Paper.entries.filter { it != Paper.C5 }.flatMap { listOf(300 to PrintOptions(it), 360 to PrintOptions(it)) } + listOf(
            360 to PrintOptions(color = true),
            360 to PrintOptions(color = true, duplex = Duplex.SHORT_EDGE, tray = Tray.TRAY2),
            360 to PrintOptions(dpi = 300, color = true, tray = Tray.MULTIPURPOSE),
            360 to PrintOptions(color = true, mediaType = MediaType.GLOSSY_PHOTO),
        )
        for ((dpi, options) in cases) {
            val encoder = EscprEncoder(options, full(dpi))
            val window = encoder.window
            val quality = when {
                options.mediaType == MediaType.GLOSSY_PHOTO -> "PMPHOTO_HIGH"
                options.dpi == 300 -> "PLAIN_DRAFT"
                else -> "PLAIN_NORMAL"
            }
            val slot = when (options.tray) {
                Tray.TRAY2 -> "Cassette2"
                Tray.MULTIPURPOSE -> "RearPaperFeed"
                else -> "Auto"
            }
            val process = ProcessBuilder(
                reference, "x", "${window.width}", "${window.height}", "$dpi", if (options.color) "COLOR" else "MONO",
                names[options.paper] ?: options.paper.ps, quality, if (options.duplex == Duplex.NONE) "None" else "DuplexTumble",
                slot, "0", "0", "0", "Off",
            ).redirectError(ProcessBuilder.Redirect.DISCARD).start()
            val result = ByteArrayOutputStream()
            val reader = kotlin.concurrent.thread { process.inputStream.copyTo(result) }
            process.outputStream.buffered().use { input ->
                input.write(2) // Epson's wrapper never says more than this.
                val row = ByteArray(window.width * encoder.channels)
                for ((i, page) in pages.withIndex()) {
                    input.write(2 - i)
                    val rows = source.open(page, window, Flip.NONE, encoder.channels)
                    for (y in 0 until window.height) rows.read(y, row).also { input.write(row) }
                }
            }
            reader.join()
            assertArrayEquals("$dpi $options", result.toByteArray(), print(options, full(dpi), pages))
        }
    }
}
