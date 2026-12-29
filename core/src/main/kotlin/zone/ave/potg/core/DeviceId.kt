// SPDX-License-Identifier: GPL-3.0-or-later
package zone.ave.potg.core

/**
 * An IEEE 1284 device ID, such as `MFG:Brother;CMD:PJL,HBP,URF;MDL:MFC-L2800DW;`.
 * Keys are trimmed and matched without regard to case, since printers are sloppy about both.
 */
class DeviceId(private val fields: Map<String, String>) {
    val make get() = first("MFG", "MFR", "MANUFACTURER")
    val model get() = first("MDL", "MODEL")
    val makeAndModel
        get() = model?.let { model -> make?.takeIf { !model.startsWith(it, ignoreCase = true) }?.let { "$it $model" } ?: model }
    val serial get() = first("SN", "SERN", "SERIALNUMBER")
    val urf get() = first("URF")
    val commands: List<String>
        get() = first("CMD", "COMMAND SET").orEmpty().split(',').map { it.trim().uppercase() }.filter { it.isNotEmpty() }

    private fun first(vararg keys: String) = keys.firstNotNullOfOrNull { fields[it]?.ifEmpty { null } }

    companion object {
        fun parse(text: String): DeviceId {
            val fields = LinkedHashMap<String, String>()
            for (part in text.split(';')) {
                val colon = part.indexOf(':')
                if (colon > 0) fields.putIfAbsent(part.substring(0, colon).trim().uppercase(), part.substring(colon + 1).trim())
            }
            return DeviceId(fields)
        }

        /** Decodes a GET_DEVICE_ID reply: a big-endian length that includes itself, then text. */
        fun textFromReply(reply: ByteArray, received: Int): String? {
            if (received <= 2) return null
            // The length field is unreliable in practice, so the byte count received is used instead.
            return String(reply, 2, received - 2, Charsets.ISO_8859_1).trimEnd('\u0000').trim().ifEmpty { null }
        }
    }
}

enum class Driver(val label: String) {
    HBP("Brother laser (HBP)"),
    IPP("IPP (AirPrint, Mopria)"),
    FOO2ZJS("foo2zjs"),
    ESCPR("Epson ESC/P-R"),
    HPLIP("HPLIP"),
    CAPT("Canon CAPT"),
    GUTENPRINT("Gutenprint"),
    PCL5("PCL 5 (mono)"),
    POSTSCRIPT("PostScript"),
    URF("AirPrint raster (URF)"),
}

/** A driver, and for the drivers that need to be told the printer's model, which one. */
data class DriverChoice(val driver: Driver, val model: PrinterModel? = null) {
    val label get() = if (model == null) driver.label else "${model.name} (${driver.label})"

    /** Survives being stored; see [Drivers.restore]. */
    val key get() = if (model == null) driver.name else "${driver.name}/${model.id}"
}

/** A printer that one of the external drivers knows. */
data class PrinterModel(val driver: Driver, val id: String, val name: String, val needsFirmware: Boolean = false)

/** Knows which printers can be driven, and how. */
class Drivers(
    private val foo2zjs: Foo2zjsTable,
    val escpr: EscprTable,
    val hplip: HplipTable,
    gutenprint: List<PrinterModel>,
    gutenprintIds: Map<String, String>,
) {
    val models: List<PrinterModel> = (foo2zjs.models + escpr.models + hplip.models + CaptModel.models + gutenprint).sortedBy { it.name.lowercase() }

    private val byName = HashMap<String, MutableList<PrinterModel>>().also { index ->
        fun add(model: PrinterModel, name: String) = index.getOrPut(normalize(name)) { mutableListOf() }.let { if (model !in it) it += model }
        // Gutenprint goes last: where others know a printer too, it often only has a generic entry for it.
        for (model in foo2zjs.models) {
            add(model, model.name)
            foo2zjs.reportedName(model)?.let { add(model, it) }
        }
        for (model in escpr.models) {
            add(model, model.name)
            escpr.reportedName(model)?.let { add(model, it) }
        }
        for (model in hplip.models) {
            add(model, model.name)
            add(model, hplip.reportedName(model))
        }
        for (model in CaptModel.models) {
            add(model, model.name)
            add(model, CaptModel.of(model).reportedName)
        }
        for (model in gutenprint) {
            add(model, model.name)
            val id = DeviceId.parse(gutenprintIds[model.id].orEmpty())
            if (id.model != null) add(model, "${id.make.orEmpty()} ${id.model}")
        }
    }

    /** Drivers that should work, best first. */
    fun candidates(id: DeviceId?, hasRaw: Boolean, hasIpp: Boolean): List<DriverChoice> = buildList {
        val commands = id?.commands.orEmpty()
        val brother = id?.make.orEmpty().startsWith("brother", ignoreCase = true)
        if (hasRaw && brother && commands.any { it == "HBP" || it == "XL2HB" }) add(DriverChoice(Driver.HBP))
        if (hasIpp) add(DriverChoice(Driver.IPP))
        if (hasRaw) {
            if (id?.model != null) {
                byName[normalize("${id.make.orEmpty()} ${id.model}")].orEmpty().forEach { add(DriverChoice(it.driver, it)) }
            }
            if (none { it.driver == Driver.ESCPR } && commands.any { it.startsWith("ESCPR") }) {
                add(DriverChoice(Driver.ESCPR, EscprTable.GENERIC))
            }
            if (commands.any { it in PCL }) add(DriverChoice(Driver.PCL5))
            if (commands.any { it.startsWith("POSTSCRIPT") || it == "PS" || it.startsWith("BR-SCRIPT") }) add(DriverChoice(Driver.POSTSCRIPT))
            if (id?.urf != null || "URF" in commands) add(DriverChoice(Driver.URF))
        }
    }

    fun restore(key: String?): DriverChoice? {
        val driver = Driver.entries.firstOrNull { it.name == key?.substringBefore('/') } ?: return null
        if (driver !in WITH_MODELS) return DriverChoice(driver)
        val id = key!!.substringAfter('/')
        return (models + EscprTable.GENERIC).firstOrNull { it.driver == driver && it.id == id }?.let { DriverChoice(driver, it) }
    }

    /** Whether the app turns grays into dots itself. Otherwise the printer or an external driver does. */
    fun makesDots(choice: DriverChoice?): Boolean = when (choice?.driver) {
        Driver.HBP, Driver.PCL5, Driver.CAPT, Driver.FOO2ZJS -> true
        Driver.HPLIP -> hplip.features(choice.model!!).modes.any { it.isBits }
        else -> false
    }

    /** Like [makesDots], but for one job, as some HP printers only need it in some modes. */
    fun makesDots(choice: DriverChoice?, options: PrintOptions): Boolean =
        if (choice?.driver == Driver.HPLIP) hplip.features(choice.model!!).mode(options).isBits else makesDots(choice)

    /** Whether pages may come out in color, as far as is known. [urf] is what the printer says about itself. */
    fun hasColor(choice: DriverChoice?, urf: String?): Boolean = when (choice?.driver) {
        Driver.HBP, Driver.PCL5, Driver.CAPT, Driver.FOO2ZJS -> false
        Driver.URF, Driver.IPP -> urf == null || UrfCapabilities(urf).color
        Driver.ESCPR -> escpr.features(choice.model!!).color
        Driver.HPLIP -> hplip.features(choice.model!!).modes.any { it.color }
        Driver.GUTENPRINT, Driver.POSTSCRIPT, null -> true
    }

    /** The [PrintOptions.lightness] to use until the user picks one. HBP's was chosen on paper, on an MFC-L2800DW. */
    fun defaultLightness(choice: DriverChoice?): Int = if (choice?.driver == Driver.HBP) 2 else 0

    fun foo2zjs(options: PrintOptions, model: PrinterModel) = foo2zjs.job(options, model)

    fun trays(choice: DriverChoice?): List<Tray> = when (choice?.driver) {
        Driver.FOO2ZJS -> foo2zjs.trays(choice.model!!)
        Driver.ESCPR -> escpr.trays(choice.model!!)
        Driver.HPLIP -> hplip.trays(choice.model!!)
        Driver.CAPT, Driver.URF, null -> listOf(Tray.AUTO)
        Driver.POSTSCRIPT -> listOf(Tray.AUTO, Tray.MANUAL)
        else -> Tray.entries
    }

    fun mediaTypes(choice: DriverChoice?): List<MediaType> = when (choice?.driver) {
        Driver.HBP -> MediaType.entries.filter { it.pjl != null }
        Driver.FOO2ZJS -> foo2zjs.mediaTypes(choice.model!!)
        Driver.ESCPR -> escpr.mediaTypes(choice.model!!)
        Driver.HPLIP -> hplip.mediaTypes(choice.model!!)
        Driver.CAPT -> CaptModel.TYPES
        Driver.IPP -> MediaType.entries
        Driver.GUTENPRINT -> MediaType.entries.filter { it.gutenprint.isNotEmpty() }
        Driver.PCL5 -> listOf(
            MediaType.PLAIN, MediaType.BOND, MediaType.RECYCLED, MediaType.ENVELOPE, MediaType.LABELS, MediaType.TRANSPARENCY,
        )
        Driver.POSTSCRIPT, Driver.URF, null -> listOf(MediaType.PLAIN)
    }

    companion object {
        private val PCL = setOf("PCL", "PCL5", "PCL5E", "PCL5C", "PCL 5", "PCL 5E", "PCL 5C")

        /** These cannot be used without a model. */
        val WITH_MODELS = setOf(Driver.FOO2ZJS, Driver.ESCPR, Driver.HPLIP, Driver.CAPT, Driver.GUTENPRINT)

        /** Takes the tables in the app's assets. The one for Gutenprint is the output of `gutenprint_filter list`. */
        fun load(foo2zjs: String, escpr: String, hplip: String, gutenprint: String): Drivers {
            val rows = gutenprint.lineSequence().filter { it.isNotEmpty() }.map { it.split('\t') }.toList()
            return Drivers(
                Foo2zjsTable(foo2zjs),
                EscprTable(escpr),
                HplipTable(hplip),
                rows.map { PrinterModel(Driver.GUTENPRINT, it[0], it[1]) },
                rows.associate { it[0] to it[2] },
            )
        }

        /** "Hewlett-Packard HP LaserJet P1005 Series" and "HP LaserJet P1005" both become "hplaserjetp1005". */
        internal fun normalize(name: String): String {
            val words = name.lowercase().replace("hewlett-packard", "hp").replace("seiko epson", "epson")
                .split(Regex("[^a-z0-9+]+")).filter { it.isNotEmpty() && it != "series" }
            // The make is often part of the model name as well.
            return words.filterIndexed { i, word -> i == 0 || word != words[0] }.joinToString("")
        }
    }
}

/** The parts of a URF capability string that matter here. See the RS, DM and W8/SRGB24 keys. */
class UrfCapabilities(text: String?) {
    private val keys = text.orEmpty().split(',').map { it.trim().uppercase() }.filter { it.isNotEmpty() }

    val resolutions: List<Int> = keys.firstOrNull { it.startsWith("RS") }
        ?.drop(2)?.split('-')?.mapNotNull { it.toIntOrNull() }?.sorted().orEmpty()
    val color = keys.any { it.startsWith("SRGB24") }
    val gray = keys.isEmpty() || keys.any { it == "W8" || it.startsWith("W8-") }
    val duplex = keys.any { it.startsWith("DM") }
    val sheetBack = when (keys.firstOrNull { it.startsWith("DM") }) {
        "DM2" -> SheetBack.FLIPPED
        "DM3" -> SheetBack.ROTATED
        "DM4" -> SheetBack.MANUAL_TUMBLE
        else -> SheetBack.NORMAL
    }
}

/** The best resolution the printer has for [wanted]: the highest one not above it, else the lowest. */
fun pickResolution(wanted: Int, supported: List<Int>): Int =
    supported.filter { it <= wanted }.maxOrNull() ?: supported.minOrNull() ?: wanted
