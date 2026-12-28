// SPDX-License-Identifier: GPL-3.0-or-later
// Follows the ESC/P-R driver for Linux, Copyright (C) Seiko Epson Corporation 2002-2016.
package zone.ave.potg.core

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.OutputStream

/** Printers that Epson's ESC/P-R driver knows. The table is made by tools/escpr-table.py, which describes its format. */
class EscprTable(text: String) {
    /** What a group of printers can do. [types] has the qualities for each of Epson's names for a paper type. */
    class Features(
        val dpi: Int,
        val color: Boolean,
        val duplex: Boolean,
        val papers: Set<String>,
        val slots: Set<String>,
        val types: Map<String, String>,
    )

    private val rows = text.lineSequence().filter { it.isNotEmpty() }.map { it.split('\t') }.toList()
    private val classes = rows.filter { it[0] == "C" }.associate { row ->
        row[1] to Features(
            dpi = row[2].toInt(),
            color = 'C' in row[3],
            duplex = 'D' in row[3],
            papers = row[4].split(',').toSet(),
            slots = row[5].split(',').toSet(),
            types = row[6].split(',').associate { it.substringBefore(':') to it.substringAfter(':') },
        )
    }
    private val printers = rows.filter { it[0] == "M" }.associateBy { it[3] }

    val models = printers.keys.map { PrinterModel(Driver.ESCPR, it, it) }

    fun reportedName(model: PrinterModel) = printers[model.id]?.let { "Epson ${it[2]}" }

    fun features(model: PrinterModel) = if (model == GENERIC) GENERIC_FEATURES else classes.getValue(printers.getValue(model.id)[1])

    fun trays(model: PrinterModel) =
        features(model).run { Tray.entries.filter { it == Tray.AUTO || slotOf(it, slots) != null } }

    fun mediaTypes(model: PrinterModel) =
        features(model).run { MediaType.entries.filter { typeOf(it, types) != null } }

    companion object {
        /** For printers that say they speak ESC/P-R but are newer than the table. */
        val GENERIC = PrinterModel(Driver.ESCPR, "generic", "Epson inkjet")
        private val GENERIC_FEATURES = Features(
            360, color = true, duplex = true, Paper.entries.map { it.name }.toSet(), emptySet(), mapOf("PLAIN" to "n"),
        )

        private val SLOTS = mapOf(
            Tray.TRAY1 to listOf("Cassette1", "Upper", "Cassette"),
            Tray.TRAY2 to listOf("Cassette2", "Lower"),
            Tray.TRAY3 to listOf("Cassette3"),
            Tray.MULTIPURPOSE to listOf("RearPaperFeed"),
            Tray.MANUAL to listOf("Rear", "ManualFeed"),
        )
        private val TYPES = mapOf(
            MediaType.PLAIN to listOf("PLAIN"),
            MediaType.THICK to listOf("THICK", "THICK1"),
            MediaType.RECYCLED to listOf("RECYCLED"),
            MediaType.ENVELOPE to listOf("ENV"),
            MediaType.MATTE_PHOTO to listOf("PMMATT", "SFINE"),
            MediaType.GLOSSY_PHOTO to
                listOf("PMPHOTO", "PLATINA", "GLOSSYPHOTO", "LCPP", "GPPAPER", "PSGLOS", "GLOSSYCAST"),
        )

        internal fun slotOf(tray: Tray, slots: Set<String>) = SLOTS[tray]?.firstOrNull { it in slots }
        internal fun typeOf(type: MediaType, types: Map<String, String>) = TYPES[type]?.firstOrNull { it in types }
    }
}

/** Epson inkjets that take finished RGB pictures and do the rest themselves. */
class EscprEncoder(private val options: PrintOptions, private val features: EscprTable.Features) : PageEncoder {
    /** The page and its printable area, in pixels at the printer's resolution. */
    private class Geometry(val width: Int, val height: Int, val left: Int, val top: Int, val areaWidth: Int, val areaHeight: Int)

    private val geometry: Geometry
    private val quality: Int
    private val type: Int
    private val source: Pair<Int, Int>
    private val color = options.color && features.color

    init {
        geometry = GEOMETRY[features.dpi to options.paper]?.takeIf { options.paper.name in features.papers }
            ?: throw IOException("This printer does not take ${options.paper.label} paper")
        if (options.duplex != Duplex.NONE && !features.duplex) throw IOException("This printer cannot print on both sides")
        val name = EscprTable.typeOf(options.mediaType, features.types)
            ?: throw IOException("This printer has no paper type \"${options.mediaType.label}\"")
        type = TYPE_CODES.getValue(name)
        val photo = options.mediaType == MediaType.GLOSSY_PHOTO || options.mediaType == MediaType.MATTE_PHOTO
        val wanted = if (options.dpi < 600 || options.tonerSave) "dnh" else if (photo) "hnd" else "nhd"
        quality = "dnh".indexOf(wanted.first { it in features.types.getValue(name) })
        source = if (options.tray == Tray.AUTO) 1 to 0xff else {
            val slot = EscprTable.slotOf(options.tray, features.slots)
                ?: throw IOException("This printer has no tray \"${options.tray.label}\"")
            SLOT_CODES.getValue(slot)
        }
    }

    override val window = geometry.run { RasterWindow(left, top, areaWidth, areaHeight, features.dpi) }
    override val channels = if (color) 3 else 1
    override val sheetBack = SheetBack.ROTATED

    private var totalPages = 0
    private var pagesDone = 0

    override fun begin(out: OutputStream, totalPages: Int) {
        this.totalPages = totalPages
        out.write(EXIT_PACKET_MODE)
        out.ascii("$ESC@")
        remote(out) {
            it.command("TI", 0, 0x07, 0x6c, 1, 1, 1, 1, 1)
            it.command("JS", 0, 0, 0, 0)
            it.command("JH", 0, 0, 0, 0, 0, 0, *"ESCPRLib".map { c -> c.code }.toIntArray())
            it.command("HD", 0, 3, 4)
            it.command("PP", 0, source.first, source.second)
            it.command("US", 0, 5, 0)
            it.command("US", 0, 8, 0)
            if (options.duplex != Duplex.NONE) it.command("DP", 0, 2)
        }
        out.ascii("$ESC(R")
        out.write(byteArrayOf(6, 0, 0))
        out.ascii("ESCPR")
        // Paper type, quality, mono, then brightness, contrast and saturation, and no palette.
        out.command('q', "setq") { it.write(byteArrayOf(type.toByte(), quality.toByte(), if (color) 0 else 1, 0, 0, 0, 0, 0, 0)) }
        val binding = when (options.duplex) {
            Duplex.NONE -> 0
            Duplex.SHORT_EDGE -> 1
            Duplex.LONG_EDGE -> 2
        }
        out.command('q', "seti") { it.write(ByteArray(9)); it.write(binding) }
        out.command('j', "setj") {
            it.writeInt(geometry.width)
            it.writeInt(geometry.height)
            it.writeShort(geometry.top)
            it.writeShort(geometry.left)
            it.writeInt(geometry.areaWidth)
            it.writeInt(geometry.areaHeight)
            it.write(if (features.dpi == 300) 2 else 0)
            it.write(0) // Prints in both directions of the head's movement.
        }
    }

    override fun page(out: OutputStream, rows: Rows) {
        startPage(out)
        val width = geometry.areaWidth
        val row = ByteArray(width * channels)
        val rgb = if (color) row else ByteArray(width * 3)
        var empty = true
        for (y in 0 until geometry.areaHeight) {
            rows.read(y, row)
            if (row.all { it == WHITE }) continue
            if (!color) for (x in 0 until width) rgb.fill(row[x], 3 * x, 3 * x + 3)
            line(out, y, rgb, width)
            empty = false
        }
        if (empty && options.duplex != Duplex.NONE) blankLine(out)
        endPage(out)
    }

    private fun startPage(out: OutputStream) {
        out.command('p', "sttp") {}
        // How many pages follow this one, where 2 stands for more than one.
        out.command('p', "setn") { it.write((totalPages - pagesDone - 1).coerceIn(0, 2)) }
    }

    private fun endPage(out: OutputStream) {
        val sheetContinues = options.duplex != Duplex.NONE && pagesDone % 2 == 0
        out.command('p', "endp") { it.write(if (sheetContinues) 1 else 0) }
        pagesDone++
    }

    private fun blankLine(out: OutputStream) = line(out, 0, byteArrayOf(WHITE, WHITE, WHITE), 1)

    private fun line(out: OutputStream, y: Int, rgb: ByteArray, width: Int) {
        val packed = packPixels(rgb, width)
        val data = packed ?: rgb
        out.command('d', "dsnd") {
            it.writeShort(0)
            it.writeShort(y)
            it.write(if (packed != null) 1 else 0)
            it.writeShort(data.size)
            it.write(data)
        }
    }

    override fun abortPage(out: OutputStream) = endPage(out)

    override fun end(out: OutputStream) {
        if (options.duplex != Duplex.NONE && pagesDone % 2 == 1) {
            out.command('p', "sttp") {}
            blankLine(out)
            endPage(out)
        }
        out.command('j', "endj") {}
        out.ascii("$ESC@")
        remote(out) {
            if (options.duplex != Duplex.NONE) it.command("LD")
            it.command("JE", 0)
        }
    }

    private fun remote(out: OutputStream, commands: (OutputStream) -> Unit) {
        out.ascii("$ESC(R")
        out.write(byteArrayOf(8, 0, 0))
        out.ascii("REMOTE1")
        commands(out)
        out.write(byteArrayOf(0x1b, 0, 0, 0))
    }

    private fun OutputStream.command(name: String, vararg parameters: Int) {
        ascii(name)
        write(parameters.size)
        write(0)
        for (p in parameters) write(p)
    }

    /** ESC, class, little-endian length, name, then the parameters, which are big-endian. */
    private fun OutputStream.command(kind: Char, name: String, parameters: (DataOutputStream) -> Unit) {
        val body = ByteArrayOutputStream()
        parameters(DataOutputStream(body))
        write(0x1b)
        write(kind.code)
        for (shift in 0..24 step 8) write(body.size() shr shift)
        ascii(name)
        body.writeTo(this)
    }

    private companion object {
        const val WHITE: Byte = -1
        val EXIT_PACKET_MODE = byteArrayOf(0, 0, 0, 0x1b, 1) + "@EJL 1284.4\n@EJL     \n".toByteArray()

        val SLOT_CODES = mapOf(
            "RearPaperFeed" to (1 to 0),
            "Cassette1" to (1 to 1), "Upper" to (1 to 1), "Cassette" to (1 to 1),
            "Cassette2" to (1 to 2), "Lower" to (1 to 2),
            "Cassette3" to (1 to 3),
            "Rear" to (2 to 0), "ManualFeed" to (2 to 0),
        )
        val TYPE_CODES = mapOf(
            "PLAIN" to 0x00, "THICK" to 0x2f, "THICK1" to 0x41, "RECYCLED" to 0x37, "ENV" to 0x25,
            "PMMATT" to 0x05, "SFINE" to 0x1d, "PMPHOTO" to 0x0b, "PLATINA" to 0x26, "GLOSSYPHOTO" to 0x2b,
            "LCPP" to 0x34, "GPPAPER" to 0x06, "PSGLOS" to 0x0c, "GLOSSYCAST" to 0x2c,
        )
        val GEOMETRY = mapOf(
            (300 to Paper.A4) to Geometry(2480, 3507, 35, 35, 2410, 3437),
            (300 to Paper.A5) to Geometry(1748, 2480, 35, 35, 1678, 2410),
            (300 to Paper.A6) to Geometry(1240, 1748, 35, 35, 1170, 1678),
            (300 to Paper.B5) to Geometry(2149, 3035, 35, 35, 2079, 2965),
            (300 to Paper.LETTER) to Geometry(2550, 3300, 35, 35, 2480, 3230),
            (300 to Paper.LEGAL) to Geometry(2550, 4200, 35, 35, 2480, 4130),
            (300 to Paper.EXECUTIVE) to Geometry(2175, 3150, 35, 35, 2105, 3080),
            (300 to Paper.DL) to Geometry(1299, 2598, 59, 35, 1181, 2327),
            (360 to Paper.A4) to Geometry(2976, 4209, 42, 42, 2892, 4125),
            (360 to Paper.A5) to Geometry(2098, 2976, 42, 42, 2014, 2892),
            (360 to Paper.A6) to Geometry(1488, 2098, 42, 42, 1404, 2014),
            (360 to Paper.B5) to Geometry(2580, 3643, 42, 42, 2496, 3559),
            (360 to Paper.LETTER) to Geometry(3060, 3960, 42, 42, 2976, 3876),
            (360 to Paper.LEGAL) to Geometry(3060, 5040, 42, 42, 2976, 4956),
            (360 to Paper.EXECUTIVE) to Geometry(2611, 3780, 42, 42, 2527, 3696),
            (360 to Paper.DL) to Geometry(1559, 3118, 70, 42, 1419, 2793),
        )
    }
}

/** PackBits, but counting pixels of three bytes. Null if that would make the row longer. */
internal fun packPixels(rgb: ByteArray, width: Int): ByteArray? {
    fun same(a: Int, b: Int) = rgb[3 * a] == rgb[3 * b] && rgb[3 * a + 1] == rgb[3 * b + 1] && rgb[3 * a + 2] == rgb[3 * b + 2]
    val out = ByteArrayOutputStream(width)
    var x = 0
    while (x < width) {
        var count = 1
        if (x + 1 < width && same(x, x + 1)) {
            count = 2
            while (x + count < width && count < 0x81 && same(x + count - 1, x + count)) count++
            out.write(0x101 - count)
            out.write(rgb, 3 * x, 3)
        } else {
            while (x + count + 1 < width && count < 0x80 && !same(x + count, x + count + 1)) count++
            out.write(count - 1)
            out.write(rgb, 3 * x, 3 * count)
        }
        if (out.size() > 3 * width) return null
        x += count
    }
    return out.toByteArray()
}
