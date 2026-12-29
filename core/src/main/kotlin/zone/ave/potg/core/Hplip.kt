// SPDX-License-Identifier: GPL-3.0-or-later
package zone.ave.potg.core

import java.io.IOException

/** HP printers known to HPLIP. The table is made by tools/hplip-table.py, which describes its format. */
class HplipTable(text: String) {
    class Mode(val color: Boolean, val quality: String, val dpi: Int, val space: Int, val settings: List<String>) {
        /** Whether the driver wants finished dots instead of colors. */
        val isBits get() = space == 3
    }
    class Area(val code: String, val left: Double, val bottom: Double, val right: Double, val top: Double)

    class Features(rows: List<List<String>>) {
        private val main = rows.first { it[0] == "C" }
        val language = main[2]
        val platform = main[3].takeIf { it != "-" }
        val offset = main[4]
        val duplex = 'D' in main[5]
        val rotatedBack = 'R' in main[5]
        val modes = rows.filter { it[0] == "Q" }.map {
            Mode(it[2] == "C", it[3], it[4].toInt(), it[5].toInt(), listOfNotNull(
                "color=${it[6]}", "quality=${it[7]}", it[8].takeIf { name -> name != "-" }?.let { name -> "mode=$name" }, "integer2=${it[9]}",
            ))
        }
        private val areas = rows.filter { it[0] == "P" }.associate { row ->
            val (left, bottom, right, top) = row.drop(5).map { it.toDouble() }
            (row[2] to (row[3] == "D")) to Area(row[4], left, bottom, right, top)
        }
        val trays = rows.filter { it[0] == "S" }.associate { it[2] to it[3] }
        val types = rows.filter { it[0] == "T" }.associate { it[2] to (it[3] to it[4]) }

        fun mode(options: PrintOptions): Mode {
            val qualities = when {
                options.mediaType == MediaType.GLOSSY_PHOTO -> listOf("P", "N", "D")
                options.mediaType == MediaType.PLAIN && (options.dpi < 600 || options.tonerSave) -> listOf("D", "N", "P")
                else -> listOf("N", "P", "D")
            }
            return modes.minWith(compareBy({ it.color != options.color }, { qualities.indexOf(it.quality) }))
        }

        fun area(paper: Paper, twoSided: Boolean) = areas[paper.name to twoSided]
    }

    private val rows = text.lineSequence().filter { it.isNotEmpty() }.map { it.split('\t') }.toList()
    private val classes by lazy { rows.filter { it[0] != "M" }.groupBy { it[1] }.mapValues { Features(it.value) } }
    private val printers = rows.filter { it[0] == "M" }.associateBy { it[3] }

    val models = printers.keys.map { PrinterModel(Driver.HPLIP, it, it) }

    fun reportedName(model: PrinterModel) = "HP ${printers.getValue(model.id)[2]}"
    fun features(model: PrinterModel) = classes.getValue(printers.getValue(model.id)[1])
    fun trays(model: PrinterModel) = features(model).trays.let { trays -> Tray.entries.filter { it == Tray.AUTO || it.name in trays } }
    fun mediaTypes(model: PrinterModel) =
        features(model).types.let { types -> MediaType.entries.filter { it == MediaType.PLAIN || it.name in types } }
}

/** HP inkjets and lasers, using the open source part of HP's own Linux driver. */
class HplipEncoder(private val options: PrintOptions, private val printer: HplipTable.Features, program: Program) :
    ProcessEncoder(program) {
    private val mode: HplipTable.Mode
    private val area: HplipTable.Area
    private val bits: Boolean
    private val twoSided = options.duplex != Duplex.NONE
    override val window: RasterWindow
    override val channels: Int
    override val sheetBack = if (printer.rotatedBack) SheetBack.ROTATED else SheetBack.NORMAL

    init {
        if (twoSided && !printer.duplex) throw IOException("This printer cannot print on both sides")
        area = printer.area(options.paper, twoSided) ?: throw IOException(
            if (printer.area(options.paper, false) == null) "This printer does not take ${options.paper.label} paper"
            else "This printer cannot print on both sides of ${options.paper.label} paper"
        )
        if (options.tray != Tray.AUTO && options.tray.name !in printer.trays) throw IOException("This printer has no tray \"${options.tray.label}\"")
        if (options.mediaType != MediaType.PLAIN && options.mediaType.name !in printer.types) {
            throw IOException("This printer has no paper type \"${options.mediaType.label}\"")
        }
        mode = printer.mode(options)
        bits = mode.isBits
        channels = if (options.color && mode.color) 3 else 1
        val scale = mode.dpi / 72.0
        window = RasterWindow(
            // Like HP's filter, this rounds to whole points first.
            area.left.toInt() * mode.dpi / 72,
            (options.paper.heightPt.toInt() - (options.paper.heightPt - area.top).toInt()) * mode.dpi / 72,
            ((options.paper.widthPt - area.left - area.right) * scale).toInt() / 8 * 8,
            ((options.paper.heightPt - area.top - area.bottom) * scale).toInt(), mode.dpi,
        )
    }

    private var totalPages = 0
    private var pagesStarted = 0
    private val rowSize = if (bits) window.width / 8 else window.width * 3

    override fun begin(out: java.io.OutputStream, totalPages: Int) {
        this.totalPages = totalPages
        super.begin(out, totalPages)
    }

    override fun arguments() = buildList {
        add(printer.language)
        add("${window.width}")
        add("${window.height}")
        add("$totalPages")
        add("dpi=${mode.dpi}")
        add("space=${mode.space}")
        addAll(mode.settings)
        printer.platform?.let { add("platform=$it") }
        add("offset=${printer.offset}")
        add("paper=${area.code}")
        add("left=${window.x}")
        add("top=${window.y}")
        add("paperwidth=${options.paper.widthPt.toInt() * mode.dpi / 72}")
        add("paperheight=${options.paper.heightPt.toInt() * mode.dpi / 72}")
        add("source=${printer.trays[options.tray.name] ?: "0"}")
        val (type, subtype) = printer.types[options.mediaType.name] ?: ("0" to "0")
        add("type=$type")
        add("subtype=$subtype")
        add("duplex=${options.duplex.ordinal}")
    }

    override fun startPage() {
        pagesStarted++
        input.write('P'.code)
    }

    override fun writeRows(rows: Rows) {
        val row = ByteArray(window.width * channels)
        val sent = if (channels == 3) row else ByteArray(rowSize)
        val halftoner = Halftoner(window.width, options.halftone, options.lightness)
        for (y in 0 until window.height) {
            rows.read(y, row)
            if (bits) halftoner.convert(row, sent, y)
            else if (channels == 1) for (i in sent.indices) sent[i] = row[i / 3]
            input.write(sent)
            rowsLeft--
        }
    }

    override fun writeBlankRow() = input.write(ByteArray(rowSize) { if (bits) 0 else -1 })

    override fun finish() {
        // These printers wait for the back of the last sheet.
        if (twoSided && pagesStarted % 2 == 1) {
            startPage()
            repeat(window.height) { writeBlankRow() }
        }
        input.write('E'.code)
    }
}
