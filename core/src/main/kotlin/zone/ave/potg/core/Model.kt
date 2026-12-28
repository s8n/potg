// SPDX-License-Identifier: GPL-3.0-or-later
package zone.ave.potg.core

import kotlin.math.roundToInt

/** Sizes are in points (1/72 inch), portrait. [pjl] and [pcl] are the printer's own names for the size. */
enum class Paper(
    val label: String,
    val widthPt: Double,
    val heightPt: Double,
    val pjl: String,
    val pcl: Int,
    val pwg: String,
    /** The name in Gutenprint and PostScript. */
    val ps: String,
) {
    A4("A4", 595.276, 841.890, "A4", 26, "iso_a4_210x297mm", "A4"),
    A5("A5", 419.528, 595.276, "A5", 25, "iso_a5_148x210mm", "A5"),
    A6("A6", 297.638, 419.528, "A6", 24, "iso_a6_105x148mm", "A6"),
    B5("B5 (JIS)", 515.906, 728.504, "B5", 45, "jis_b5_182x257mm", "B5"),
    LETTER("Letter", 612.0, 792.0, "LETTER", 2, "na_letter_8.5x11in", "Letter"),
    LEGAL("Legal", 612.0, 1008.0, "LEGAL", 3, "na_legal_8.5x14in", "Legal"),
    EXECUTIVE("Executive", 522.0, 756.0, "EXECUTIVE", 1, "na_executive_7.25x10.5in", "Executive"),
    DL("DL envelope", 311.811, 623.622, "DL", 90, "iso_dl_110x220mm", "DL"),
    C5("C5 envelope", 459.213, 649.134, "C5", 91, "iso_c5_162x229mm", "C5");

    fun widthPx(dpi: Int) = (widthPt * dpi / 72).roundToInt()
    fun heightPx(dpi: Int) = (heightPt * dpi / 72).roundToInt()
}

enum class Duplex(val ipp: String) {
    NONE("one-sided"),
    LONG_EDGE("two-sided-long-edge"),
    SHORT_EDGE("two-sided-short-edge"),
}

/**
 * Where the paper comes from. Every printer language has its own idea of trays, so not every driver has all
 * of these. [ipp] lists the names a printer may use for it, the most likely first.
 */
enum class Tray(val label: String, val pjl: String, val ipp: List<String>, val gutenprint: List<String>) {
    AUTO("Automatic", "AUTO", listOf("auto"), listOf()),
    TRAY1("Tray 1", "T1", listOf("tray-1", "main", "top"), listOf("Upper", "Cassette", "Standard")),
    TRAY2("Tray 2", "T2", listOf("tray-2", "alternate", "middle", "bottom"), listOf("Lower")),
    TRAY3("Tray 3", "T3", listOf("tray-3", "bottom"), listOf("LargeCapacity")),
    MULTIPURPOSE("Multi-purpose tray", "MP", listOf("by-pass-tray", "multi-purpose-tray"), listOf("MultiPurpose", "Rear")),
    MANUAL("Manual feed", "MANUAL", listOf("manual", "by-pass-tray"), listOf("Manual")),
}

/** What the paper is, which decides how hot a laser runs or how much ink an inkjet uses. */
enum class MediaType(val label: String, val pjl: String?, val ipp: List<String>, val gutenprint: List<String>) {
    PLAIN("Plain", "PLAIN", listOf("stationery"), listOf("Plain")),
    THIN("Thin", "THIN", listOf("stationery-lightweight"), listOf()),
    THICK("Thick", "THICK", listOf("stationery-heavyweight", "cardstock"), listOf()),
    THICKER("Card", "THICKER", listOf("cardstock", "stationery-heavyweight"), listOf()),
    BOND("Bond", "BOND", listOf("stationery-bond"), listOf()),
    RECYCLED("Recycled", null, listOf("stationery-recycled"), listOf()),
    ENVELOPE("Envelope", "ENV", listOf("envelope"), listOf("Envelope")),
    THICK_ENVELOPE("Envelope, thick", "ENV-THICK", listOf("envelope-heavyweight"), listOf()),
    THIN_ENVELOPE("Envelope, thin", "ENV-THIN", listOf("envelope-lightweight"), listOf()),
    LABELS("Labels", null, listOf("labels"), listOf()),
    TRANSPARENCY("Transparency", "TRANS", listOf("transparency"), listOf("Transparency")),
    MATTE_PHOTO("Matte photo paper", null, listOf("photographic-matte"), listOf("Matte", "Inkjet")),
    GLOSSY_PHOTO(
        "Glossy photo paper", null,
        listOf("photographic-glossy", "photographic-high-gloss", "photographic"),
        listOf("GlossyPhoto", "GlossyPaper", "PhotopaperPlus", "Glossy", "Photo"),
    ),
}

enum class Halftone { DIFFUSION, DOTS }

data class PrintOptions(
    val paper: Paper = Paper.A4,
    val dpi: Int = 600,
    val duplex: Duplex = Duplex.NONE,
    val copies: Int = 1,
    val color: Boolean = false,
    val tonerSave: Boolean = false,
    val halftone: Halftone = Halftone.DIFFUSION,
    /** Makes grays lighter or, below 0, darker. Only for drivers where [Drivers.makesDots] is true. */
    val lightness: Int = 0,
    val jobName: String = "potg",
    val tray: Tray = Tray.AUTO,
    val mediaType: MediaType = MediaType.PLAIN,
)

/** The part of the page, in pixels from its top left corner, that an encoder wants pixels for. */
data class RasterWindow(val x: Int, val y: Int, val width: Int, val height: Int, val dpi: Int)

/** Mirroring applied to a page before printing. Both together are a 180 degree turn. */
data class Flip(val x: Boolean, val y: Boolean) {
    companion object {
        val NONE = Flip(false, false)
        val ROTATE_180 = Flip(true, true)
    }
}

/** How a printer expects the image of the reverse side, named as in PWG 5102.4. */
enum class SheetBack {
    NORMAL, FLIPPED, ROTATED, MANUAL_TUMBLE;

    fun flip(duplex: Duplex): Flip = when {
        duplex == Duplex.NONE || this == NORMAL -> Flip.NONE
        this == FLIPPED -> if (duplex == Duplex.LONG_EDGE) Flip(false, true) else Flip(true, false)
        this == ROTATED -> if (duplex == Duplex.LONG_EDGE) Flip.ROTATE_180 else Flip.NONE
        else -> if (duplex == Duplex.SHORT_EDGE) Flip.ROTATE_180 else Flip.NONE
    }

    companion object {
        fun fromPwg(keyword: String?) = when (keyword) {
            "flipped" -> FLIPPED
            "rotated" -> ROTATED
            "manual-tumble" -> MANUAL_TUMBLE
            else -> NORMAL
        }
    }
}

/** What [parsePageRange] takes for every other page. */
const val ODD_PAGES = "odd"
const val EVEN_PAGES = "even"

/** Parses "1-3, 5, 8-" into zero-based page numbers. Blank means all pages. Returns null if invalid. */
fun parsePageRange(text: String, pageCount: Int): List<Int>? {
    when (text.trim().lowercase()) {
        ODD_PAGES -> return (0 until pageCount step 2).toList()
        EVEN_PAGES -> return (1 until pageCount step 2).toList().ifEmpty { null }
    }
    if (text.isBlank()) return (0 until pageCount).toList()
    val pages = mutableListOf<Int>()
    for (part in text.split(',')) {
        val ends = part.trim().split('-')
        if (ends.size > 2) return null
        val first = ends[0].trim().toIntOrNull() ?: return null
        val last = when {
            ends.size == 1 -> first
            ends[1].isBlank() -> pageCount
            else -> ends[1].trim().toIntOrNull() ?: return null
        }
        if (first < 1 || last < first || last > pageCount) return null
        for (p in first..last) pages += p - 1
    }
    return pages
}
