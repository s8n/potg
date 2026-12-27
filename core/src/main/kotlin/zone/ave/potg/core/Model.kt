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
) {
    A4("A4", 595.276, 841.890, "A4", 26, "iso_a4_210x297mm"),
    A5("A5", 419.528, 595.276, "A5", 25, "iso_a5_148x210mm"),
    A6("A6", 297.638, 419.528, "A6", 24, "iso_a6_105x148mm"),
    B5("B5 (JIS)", 515.906, 728.504, "B5", 45, "jis_b5_182x257mm"),
    LETTER("Letter", 612.0, 792.0, "LETTER", 2, "na_letter_8.5x11in"),
    LEGAL("Legal", 612.0, 1008.0, "LEGAL", 3, "na_legal_8.5x14in"),
    EXECUTIVE("Executive", 522.0, 756.0, "EXECUTIVE", 1, "na_executive_7.25x10.5in"),
    DL("DL envelope", 311.811, 623.622, "DL", 90, "iso_dl_110x220mm"),
    C5("C5 envelope", 459.213, 649.134, "C5", 91, "iso_c5_162x229mm");

    fun widthPx(dpi: Int) = (widthPt * dpi / 72).roundToInt()
    fun heightPx(dpi: Int) = (heightPt * dpi / 72).roundToInt()
}

enum class Duplex(val ipp: String) {
    NONE("one-sided"),
    LONG_EDGE("two-sided-long-edge"),
    SHORT_EDGE("two-sided-short-edge"),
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
    val jobName: String = "potg",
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

/** Parses "1-3, 5, 8-" into zero-based page numbers. Blank means all pages. Returns null if invalid. */
fun parsePageRange(text: String, pageCount: Int): List<Int>? {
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
