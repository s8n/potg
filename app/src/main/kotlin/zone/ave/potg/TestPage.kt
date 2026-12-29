// SPDX-License-Identifier: GPL-3.0-or-later
package zone.ave.potg

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import androidx.core.graphics.withRotation
import java.text.DecimalFormat
import kotlin.math.cos
import kotlin.math.sin
import zone.ave.potg.core.Halftone
import zone.ave.potg.core.Halftoner
import zone.ave.potg.core.Paper

/**
 * A page in the style of the classic CUPS test page. [page] and [printer] are the two halves of the table.
 * With [grays], the current gray settings, it has a bar for every gray setting there is instead of a single one.
 */
class TestPage(
    private val paper: Paper,
    private val page: List<Pair<String, String>>,
    private val printer: List<Pair<String, String>>,
    private val grays: Pair<Halftone, Int>? = null,
) : Document {
    /** How far the bars push down what is below them. A4 and Letter have that much room to spare. */
    private val pushed = if (grays == null) 0f else BARS
    override val pageCount = 1
    override fun size(page: Int) = paper.widthPt.toFloat() to paper.heightPt.toFloat()
    override fun needsMargin(page: Int) = false

    override fun draw(page: Int, bitmap: Bitmap, matrix: Matrix) {
        val canvas = Canvas(bitmap)
        canvas.concat(matrix)
        val (w, h) = size(0)
        // Frames at 12, 18 and 24 points show how close to the edge the printer gets.
        for (inset in listOf(12f, 18f, RULER)) canvas.drawRect(inset, inset, w - inset, h - inset, line(0.5f))
        rulers(canvas, w, h)
        canvas.concat(contentMatrix())
        content(canvas, contentScale())
    }

    /** The rulers keep their real size. Everything else is laid out for A4 and shrinks to fit between them. */
    private fun contentScale(): Float {
        val (w, h) = size(0)
        return minOf(1f, (w - 2 * INSIDE) / (RIGHT + 4 - LEFT), (h - 2 * INSIDE) / (BOTTOM + pushed - TOP))
    }

    private fun contentMatrix() = Matrix().apply {
        val (w, h) = size(0)
        setTranslate(-(LEFT + RIGHT) / 2, -(TOP + BOTTOM + pushed) / 2)
        postScale(contentScale(), contentScale())
        postTranslate(w / 2, h / 2)
    }

    /** From darkest to lightest, "Fine detail" on the left and "Smooth dots" on the right. */
    private val bars = if (grays == null) emptyList() else Halftone.entries.flatMapIndexed { column, mode ->
        (-Halftoner.MAX_LIGHTNESS..Halftoner.MAX_LIGHTNESS).mapIndexed { row, lightness ->
            val left = LEFT + column * (RIGHT - LEFT + BAR_GAP) / 2 + BAR_LABEL
            val top = 357f + row * BAR_ROW
            GraySample(RectF(left, top, left + (RIGHT - LEFT - BAR_GAP) / 2 - BAR_LABEL, top + BAR_ROW - 1), mode, lightness)
        }
    }

    override fun samples(page: Int): List<GraySample> {
        val matrix = contentMatrix()
        return bars.map { bar -> GraySample(RectF().also { matrix.mapRect(it, bar.area) }, bar.mode, bar.lightness) }
    }

    private fun bars(canvas: Canvas) {
        // Without the white step, which would look like a gap here.
        val steps = 1..10
        for (mode in Halftone.entries) {
            val area = bars.first { it.mode == mode }.area
            canvas.drawText(mode.label, area.left, 343f, text(9f, bold = true))
            for (i in steps) canvas.drawText("${i * 10}%", area.left + (i - 0.5f) * area.width() / 10, 353f, text(6f, Paint.Align.CENTER))
        }
        for (bar in bars) {
            val area = bar.area
            val current = bar.mode to bar.lightness == grays
            val step = area.width() / 10
            for (i in steps) {
                val gray = 255 - i * 255 / 10
                canvas.drawRect(area.left + (i - 1) * step, area.top, area.left + i * step, area.bottom, Paint().apply {
                    color = Color.rgb(gray, gray, gray)
                })
            }
            canvas.drawText(lightnessLabel(bar.lightness), area.left - 4, area.centerY() + 2.2f, text(6.5f, Paint.Align.RIGHT, bold = current))
            if (current) {
                canvas.drawPath(Path().apply {
                    moveTo(area.left - BAR_LABEL, area.centerY() - 3.5f)
                    lineTo(area.left - BAR_LABEL + 6, area.centerY())
                    lineTo(area.left - BAR_LABEL, area.centerY() + 3.5f)
                    close()
                }, Paint(Paint.ANTI_ALIAS_FLAG))
            }
        }
        // Solid black runs through all bars in one piece, as flaws show better on a larger area.
        for (column in bars.groupBy { it.mode }.values) {
            val area = column.first().area
            canvas.drawRect(area.left + area.width() * 9 / 10, area.top, area.right, column.last().area.bottom, Paint())
        }
        val explanation = text(7.5f, Paint.Align.CENTER)
        canvas.drawText(
            "The arrow marks the current setting. Pick the bar with the most even steps, and set its Grays and Gray level in the app.",
            WIDTH / 2, 477f, explanation,
        )
        canvas.drawText(
            "In the bar you pick, the gray steps should all look different, and the solid black should have no stripes or gaps.",
            WIDTH / 2, 488f, explanation,
        )
    }

    /** For printers that turn grays into dots by themselves. */
    private fun singleBar(canvas: Canvas) {
        val step = (RIGHT - LEFT) / 11
        for (i in 0..10) {
            val gray = 255 - i * 255 / 10
            val x = LEFT + i * step
            canvas.drawRect(x, 342f, x + step, 368f, Paint().apply { color = Color.rgb(gray, gray, gray) })
            canvas.drawText("${i * 10}%", x + step / 2, 378f, text(7f, Paint.Align.CENTER))
        }
        canvas.drawRect(LEFT, 342f, RIGHT, 368f, line(0.5f))
        canvas.drawText(
            "The gray steps should all look different, and the solid black should have no stripes or gaps.",
            WIDTH / 2, 394f, text(8.5f, Paint.Align.CENTER),
        )
    }

    /** Centimeters at the top and right, inches at the bottom and left, all measured from the edge of the paper. */
    private fun rulers(canvas: Canvas, w: Float, h: Float) {
        ruler(w, CM / 10, 10, 0f) { at, length, number ->
            canvas.drawLine(at, RULER, at, RULER + length, line(0.4f))
            if (number != null) canvas.drawText(number, at + 2, RULER + 13, text(7f))
        }
        ruler(h, CM / 10, 10, CORNER) { at, length, number ->
            canvas.drawLine(w - RULER, at, w - RULER - length, at, line(0.4f))
            if (number != null) canvas.drawText(number, w - RULER - 13, at + 8, text(7f, Paint.Align.CENTER))
        }
        ruler(w, INCH / 8, 8, 0f) { at, length, number ->
            canvas.drawLine(at, h - RULER, at, h - RULER - length, line(0.4f))
            if (number != null) canvas.drawText(number, at + 2, h - RULER - 8, text(7f))
        }
        ruler(h, INCH / 8, 8, CORNER) { at, length, number ->
            canvas.drawLine(RULER, at, RULER + length, at, line(0.4f))
            if (number != null) canvas.drawText(number, RULER + 13, at + 8, text(7f, Paint.Align.CENTER))
        }
        val check = text(6f, Paint.Align.CENTER)
        canvas.drawText("Centimeters. Confirm with a ruler", w / 2, RULER + 25, check)
        canvas.drawText("Inches. Confirm with a ruler", w / 2, h - RULER - 21, check)
        canvas.withRotation(90f, w - RULER - 25, h / 2) { drawText("Centimeters. Confirm with a ruler", w - RULER - 25, h / 2, check) }
        canvas.withRotation(-90f, RULER + 25, h / 2) { drawText("Inches. Confirm with a ruler", RULER + 25, h / 2, check) }
    }

    private fun ruler(side: Float, step: Float, perUnit: Int, corner: Float, mark: (at: Float, length: Float, number: String?) -> Unit) {
        // Only the rulers across run into the corners, so that two never cross.
        val marks = (1..(side / step).toInt()).filter { it * step > RULER + corner && it * step < side - RULER - corner }
        for (i in marks) {
            when {
                // Without a number where it would run into the frame.
                i % perUnit == 0 -> mark(i * step, 14f, (i / perUnit).toString().takeIf { i * step < side - RULER - 11 })
                i % (perUnit / 2) == 0 -> mark(i * step, 8f, null)
                else -> mark(i * step, 4f, null)
            }
        }
    }

    private fun content(canvas: Canvas, scale: Float) {
        // Sizes on the page are labeled as they are printed.
        fun points(size: Float) = DecimalFormat("0.##").format(size * scale) + " pt"

        canvas.drawText("Printer Test Page", WIDTH / 2, 92f, text(30f, Paint.Align.CENTER, bold = true))

        colorWheel(canvas, 152f, 208f)
        val ramp = RectF(WIDTH / 2 - 16, 208 - RADIUS, WIDTH / 2 + 16, 208 + RADIUS)
        canvas.drawRect(ramp, Paint().apply {
            shader = LinearGradient(0f, ramp.top, 0f, ramp.bottom, Color.WHITE, Color.BLACK, Shader.TileMode.CLAMP)
        })
        canvas.drawRect(ramp, line(1f))
        canvas.drawText("W", WIDTH / 2, ramp.top - 6, text(12f, Paint.Align.CENTER))
        canvas.drawText("K", WIDTH / 2, ramp.bottom + 15, text(12f, Paint.Align.CENTER))
        for (degree in 0 until 360) {
            val (x, y) = around(443f, 208f, RADIUS, degree.toFloat())
            canvas.drawLine(443f, 208f, x, y, line(0.12f).apply { isAntiAlias = false })
        }
        for ((x, label) in listOf(152f to "Color Wheel", WIDTH / 2 to "Gray Ramp", 443f to "1 Degree Radial Lines")) {
            canvas.drawText(label, x, 318f, text(13f, Paint.Align.CENTER))
        }

        if (grays == null) singleBar(canvas) else bars(canvas)
        canvas.translate(0f, pushed)

        listOf(0.12f, 0.25f, 0.5f, 1f, 2f).forEachIndexed { i, width ->
            val y = 422f + i * 13
            canvas.drawLine(LEFT, y, 240f, y, line(width))
            canvas.drawText(points(width), 248f, y + 2.5f, text(7f))
        }
        var y = 422f
        for (size in listOf(4f, 5f, 6f, 8f, 10f, 12f)) {
            canvas.drawText("The quick brown fox, ${points(size)}", 310f, y, text(size))
            y += size * 0.6f + 7
        }

        table(canvas)
        canvas.drawText("Printed with PrintOnTheGo ${BuildConfig.VERSION_NAME}", LEFT, BOTTOM - 31, text(9f))
        cardCheck(canvas, scale)
    }

    /** Two lines as far apart as the sides of a bank card, in real size however much the rest had to shrink. */
    private fun cardCheck(canvas: Canvas, scale: Float) {
        // ISO/IEC 7810 ID-1, which most ID cards and driver's licenses follow too.
        val (side, length) = listOf("long side, 85.6 mm" to 8.56f, "short side, 54 mm" to 5.398f)
            .map { (side, cm) -> side to cm * CM / scale }.firstOrNull { it.second <= RIGHT - LEFT } ?: return
        for (x in listOf(WIDTH / 2 - length / 2, WIDTH / 2 + length / 2)) canvas.drawLine(x, BOTTOM - 16, x, BOTTOM - 2, line(0.4f / scale))
        canvas.drawText("Measure with a credit card, ID, etc. ($side)", WIDTH / 2, BOTTOM - 6, text(8.5f, Paint.Align.CENTER))
    }

    /** Every hue around the edge, fading to white in the middle. */
    private fun colorWheel(canvas: Canvas, x: Float, y: Float) {
        val hues = listOf(
            "R" to Color.RED, "Y" to Color.YELLOW, "G" to Color.GREEN, "C" to Color.CYAN, "B" to Color.BLUE, "M" to Color.MAGENTA,
        )
        canvas.drawCircle(x, y, RADIUS, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = SweepGradient(x, y, (hues + hues.first()).map { it.second }.toIntArray(), null).apply {
                setLocalMatrix(Matrix().apply { setRotate(-90f, x, y) })
            }
        })
        canvas.drawCircle(x, y, RADIUS, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(x, y, RADIUS, Color.WHITE, Color.argb(0, 255, 255, 255), Shader.TileMode.CLAMP)
        })
        canvas.drawCircle(x, y, RADIUS, line(0.5f))
        hues.forEachIndexed { i, (name, _) ->
            val (lx, ly) = around(x, y, RADIUS + 11, i * 60f - 90)
            canvas.drawText(name, lx, ly + 4, text(12f, Paint.Align.CENTER))
        }
    }

    /** What is known about the page on the left, and about the printer on the right. */
    private fun table(canvas: Canvas) {
        val middle = WIDTH / 2
        val bottom = TABLE + ROW * maxOf(page.size, printer.size)
        for ((x, title, lines) in listOf(Triple(LEFT, "Page", page), Triple(middle, "Printer", printer))) {
            canvas.drawText(title, x + 6, TABLE - 7, text(11f, bold = true))
            lines.forEachIndexed { i, (name, value) ->
                val y = TABLE + ROW * i + 14
                canvas.drawText(name, x + 6, y, text(8.5f, bold = true))
                val paint = text(8.5f)
                val room = middle - LEFT - VALUE - 4
                canvas.drawText(TextUtils.ellipsize(value, paint, room, TextUtils.TruncateAt.END).toString(), x + VALUE, y, paint)
            }
        }
        for (i in 0..maxOf(page.size, printer.size)) canvas.drawLine(LEFT, TABLE + ROW * i, RIGHT, TABLE + ROW * i, line(0.5f))
        for (x in listOf(LEFT, middle, RIGHT)) canvas.drawLine(x, TABLE, x, bottom, line(0.5f))
    }

    private fun around(x: Float, y: Float, radius: Float, degrees: Float): Pair<Float, Float> {
        val angle = Math.toRadians(degrees.toDouble())
        return x + radius * cos(angle).toFloat() to y + radius * sin(angle).toFloat()
    }

    private fun line(width: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = width
    }

    private fun text(size: Float, align: Paint.Align = Paint.Align.LEFT, bold: Boolean = false) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = size
        textAlign = align
        typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.SANS_SERIF
    }

    override fun close() = Unit

    private companion object {
        const val INCH = 72f
        const val CM = INCH / 2.54f
        const val RULER = 24f
        const val CORNER = 16f

        /** Where the rulers and what is written next to them end. */
        const val INSIDE = 54f

        /** The content, laid out for A4. */
        const val WIDTH = 595f
        const val TOP = 66f
        const val BOTTOM = 672f
        const val LEFT = 60f
        const val RIGHT = WIDTH - LEFT
        const val TABLE = 516f

        /** The extra room that the gray bars take, the height of a row, the space for the text before each bar, and the space between the columns. */
        const val BARS = 78f
        const val BAR_ROW = 12f
        const val BAR_LABEL = 46f
        const val BAR_GAP = 14f
        const val ROW = 21f

        /** Where values start in each half of the table. */
        const val VALUE = 80f
        const val RADIUS = 72f
    }
}
