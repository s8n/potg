// SPDX-License-Identifier: GPL-3.0-or-later
package zone.ave.potg

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import java.text.DecimalFormat
import kotlin.math.cos
import kotlin.math.sin
import zone.ave.potg.core.Paper

/** A page in the style of the classic CUPS test page. [page] and [printer] are the lines of the two boxes. */
class TestPage(
    private val paper: Paper,
    private val page: List<Pair<String, String>>,
    private val printer: List<Pair<String, String>>,
) : Document {
    override val pageCount = 1
    override fun size(page: Int) = paper.widthPt.toFloat() to paper.heightPt.toFloat()
    override fun needsMargin(page: Int) = false

    override fun draw(page: Int, bitmap: Bitmap, matrix: Matrix) {
        val canvas = Canvas(bitmap)
        canvas.concat(matrix)
        val (w, h) = size(0)
        // Frames at 12, 18 and 24 points show how close to the edge the printer gets.
        for (inset in listOf(12f, 18f, RULER)) canvas.drawRect(inset, inset, w - inset, h - inset, line(0.5f))
        // The rulers keep their real size. Everything else is laid out for A4 and shrinks to fit between them.
        rulers(canvas, w, h)
        val scale = minOf(1f, (w - 2 * INSIDE) / (RIGHT + 4 - LEFT), (h - 2 * INSIDE) / (BOTTOM - TOP))
        canvas.translate(w / 2, h / 2)
        canvas.scale(scale, scale)
        canvas.translate(-(LEFT + RIGHT) / 2, -(TOP + BOTTOM) / 2)
        content(canvas, scale)
    }

    /** Centimeters at the top and right, inches at the bottom and left, all measured from the edge of the paper. */
    private fun rulers(canvas: Canvas, w: Float, h: Float) {
        ruler(w, CM / 10, 10) { at, length, number ->
            canvas.drawLine(at, RULER, at, RULER + length, line(0.4f))
            if (number != null) canvas.drawText(number, at + 2, RULER + 13, text(7f))
        }
        ruler(h, CM / 10, 10) { at, length, number ->
            canvas.drawLine(w - RULER, at, w - RULER - length, at, line(0.4f))
            if (number != null) canvas.drawText(number, w - RULER - 13, at + 8, text(7f, Paint.Align.CENTER))
        }
        ruler(w, INCH / 8, 8) { at, length, number ->
            canvas.drawLine(at, h - RULER, at, h - RULER - length, line(0.4f))
            if (number != null) canvas.drawText(number, at + 2, h - RULER - 8, text(7f))
        }
        ruler(h, INCH / 8, 8) { at, length, number ->
            canvas.drawLine(RULER, at, RULER + length, at, line(0.4f))
            if (number != null) canvas.drawText(number, RULER + 13, at + 8, text(7f, Paint.Align.CENTER))
        }
    }

    private fun ruler(side: Float, step: Float, perUnit: Int, mark: (at: Float, length: Float, number: String?) -> Unit) {
        // The corners stay empty, so that two rulers never cross.
        val marks = (1..(side / step).toInt()).filter { it * step > RULER + CORNER && it * step < side - RULER - CORNER }
        for (i in marks) {
            when {
                i % perUnit == 0 -> mark(i * step, 14f, (i / perUnit).toString())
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

        val step = (RIGHT - LEFT) / 11
        for (i in 0..10) {
            val gray = 255 - i * 255 / 10
            val x = LEFT + i * step
            canvas.drawRect(x, 342f, x + step, 368f, Paint().apply { color = Color.rgb(gray, gray, gray) })
            canvas.drawText("${i * 10}%", x + step / 2, 378f, text(7f, Paint.Align.CENTER))
        }
        canvas.drawRect(LEFT, 342f, RIGHT, 368f, line(0.5f))

        listOf(0.12f, 0.25f, 0.5f, 1f, 2f).forEachIndexed { i, width ->
            val y = 402f + i * 13
            canvas.drawLine(LEFT, y, 240f, y, line(width))
            canvas.drawText(points(width), 248f, y + 2.5f, text(7f))
        }
        var y = 402f
        for (size in listOf(4f, 5f, 6f, 8f, 10f, 12f)) {
            canvas.drawText("The quick brown fox, ${points(size)}", 310f, y, text(size))
            y += size * 0.6f + 7
        }

        box(canvas, LEFT, "Page", page)
        box(canvas, WIDTH / 2 + 10, "Printer", printer)

        canvas.drawText("Printed with PrintOnTheGo ${BuildConfig.VERSION_NAME}", LEFT, 678f, text(18f, bold = true))
        listOf(
            "The rulers count from the edge of the paper: centimeters at the top and right, inches at the bottom and left.",
            "From 5 to 10 on the centimeter ruler should measure 5 cm. If it does not, the printer changes the size of pages.",
            "The three frames are 12, 18 and 24 points from the edge. Most printers cannot print all of them.",
            "The gray steps should all look different, and the solid black should have no stripes or gaps.",
        ).forEachIndexed { i, line -> canvas.drawText(line, LEFT, 698f + i * 13, text(8.5f)) }
    }

    /** Six sectors that go from black in the middle through the pure color to white. */
    private fun colorWheel(canvas: Canvas, x: Float, y: Float) {
        val circle = RectF(x - RADIUS, y - RADIUS, x + RADIUS, y + RADIUS)
        val sectors = listOf(
            "B" to Color.BLUE, "G" to Color.GREEN, "R" to Color.RED, "Y" to Color.YELLOW, "M" to Color.MAGENTA, "C" to Color.CYAN,
        )
        sectors.forEachIndexed { i, (name, color) ->
            val start = i * 60f
            canvas.drawArc(circle, start, 60f, true, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(x, y, RADIUS, intArrayOf(Color.BLACK, color, Color.WHITE), null, Shader.TileMode.CLAMP)
            })
            canvas.drawArc(circle, start, 60f, true, line(1f))
            val (lx, ly) = around(x, y, RADIUS + 11, start + 30)
            canvas.drawText(name, lx, ly + 4, text(12f, Paint.Align.CENTER))
        }
    }

    private fun box(canvas: Canvas, x: Float, title: String, lines: List<Pair<String, String>>) {
        val box = RectF(x, 502f, x + BOX, 642f)
        canvas.drawText(title, x, 494f, text(14f))
        canvas.drawRect(box.left + 4, box.top + 4, box.right + 4, box.bottom + 4, Paint().apply { color = Color.GRAY })
        canvas.drawRect(box, Paint().apply { color = Color.WHITE })
        canvas.drawRect(box, line(1f))
        lines.forEachIndexed { i, (name, value) ->
            val y = box.top + 22 + i * 20
            if (name.isNotEmpty()) canvas.drawText("$name:", x + 68, y, text(9f, Paint.Align.RIGHT))
            val paint = text(9f)
            canvas.drawText(TextUtils.ellipsize(value, paint, BOX - 82, TextUtils.TruncateAt.END).toString(), x + 74, y, paint)
        }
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

        /** Where the rulers and their numbers end. */
        const val INSIDE = 46f

        /** The content, laid out for A4. */
        const val WIDTH = 595f
        const val TOP = 66f
        const val BOTTOM = 742f
        const val LEFT = 60f
        const val RIGHT = WIDTH - LEFT
        const val BOX = 224f
        const val RADIUS = 72f
    }
}
