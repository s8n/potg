// SPDX-License-Identifier: GPL-3.0-or-later
package zone.ave.potg.core

/**
 * An IEEE 1284 device ID, such as `MFG:Brother;CMD:PJL,HBP,URF;MDL:MFC-L2800DW;`.
 * Keys are trimmed and matched without regard to case, since printers are sloppy about both.
 */
class DeviceId(private val fields: Map<String, String>) {
    val make get() = first("MFG", "MFR", "MANUFACTURER")
    val model get() = first("MDL", "MODEL")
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
    PCL5("PCL 5 (mono)"),
    URF("AirPrint raster (URF)"),
    IPP("IPP over USB"),
}

object Drivers {
    private val PCL = setOf("PCL", "PCL5", "PCL5E", "PCL5C", "PCL 5", "PCL 5E", "PCL 5C")

    /** Drivers that should work, best first. */
    fun candidates(id: DeviceId?, hasRaw: Boolean, hasIpp: Boolean): List<Driver> = buildList {
        val commands = id?.commands.orEmpty()
        val brother = id?.make.orEmpty().startsWith("brother", ignoreCase = true)
        if (hasRaw && brother && commands.any { it == "HBP" || it == "XL2HB" }) add(Driver.HBP)
        if (hasIpp) add(Driver.IPP)
        if (hasRaw && commands.any { it in PCL }) add(Driver.PCL5)
        if (hasRaw && (id?.urf != null || "URF" in commands)) add(Driver.URF)
    }
}

/** The parts of a URF capability string that matter here. See the RS, DM and W8/SRGB24 keys. */
class UrfCapabilities(text: String?) {
    private val keys = text.orEmpty().split(',').map { it.trim().uppercase() }.filter { it.isNotEmpty() }

    val resolutions: List<Int> = keys.firstOrNull { it.startsWith("RS") }
        ?.drop(2)?.split('-')?.mapNotNull { it.toIntOrNull() }?.sorted().orEmpty()
    val color = keys.any { it.startsWith("SRGB24") }
    val gray = keys.isEmpty() || "W8" in keys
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
