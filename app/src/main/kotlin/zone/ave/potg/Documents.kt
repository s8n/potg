// SPDX-License-Identifier: GPL-3.0-or-later
package zone.ave.potg

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.IOException
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import zone.ave.potg.core.DotSample
import zone.ave.potg.core.Flip
import zone.ave.potg.core.Halftone
import zone.ave.potg.core.PageSource
import zone.ave.potg.core.Paper
import zone.ave.potg.core.RasterWindow
import zone.ave.potg.core.Rows
import zone.ave.potg.core.SampledRows

/** Something with pages that can be drawn at any scale. Not thread safe. */
interface Document : AutoCloseable {
    val pageCount: Int

    /** Width and height in points. */
    fun size(page: Int): Pair<Float, Float>

    /** Whether to keep clear of the paper's edges even if the page has the paper's exact shape. */
    fun needsMargin(page: Int): Boolean

    /** Draws a page; [matrix] maps points on the page to pixels in [bitmap]. */
    fun draw(page: Int, bitmap: Bitmap, matrix: Matrix)

    /** Parts of a page, in points, that show other gray settings than the job's. Only used if the job is in gray. */
    fun samples(page: Int): List<GraySample> = emptyList()

    /** Frees what can be loaded again. The document can still be used. */
    fun release() = Unit
}

class GraySample(val area: RectF, val mode: Halftone, val lightness: Int)

class PdfDocument(file: File) : Document {
    private val renderer = try {
        PdfRenderer(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY))
    } catch (_: SecurityException) {
        throw IOException("This PDF is protected with a password")
    }
    private var open: Pair<Int, PdfRenderer.Page>? = null

    override val pageCount get() = renderer.pageCount

    private fun page(index: Int): PdfRenderer.Page {
        open?.let { (number, page) ->
            if (number == index) return page
            page.close()
            open = null
        }
        return renderer.openPage(index).also { open = index to it }
    }

    override fun size(page: Int) = page(page).let { it.width.toFloat() to it.height.toFloat() }
    override fun needsMargin(page: Int) = false
    override fun draw(page: Int, bitmap: Bitmap, matrix: Matrix) =
        page(page).render(bitmap, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)

    override fun release() {
        open?.second?.close()
        open = null
    }

    override fun close() {
        release()
        renderer.close()
    }
}

class ImageDocument(private val file: File) : Document {
    private var decoded: Bitmap? = null
    private val bitmap get() = decoded ?: decode().also { decoded = it }

    init {
        // Only looks at the start of the file, to find out now rather than while printing if this is no picture.
        try {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { _, _, _ -> throw Known }
        } catch (_: Known) {
            // It is one.
        } catch (e: IOException) {
            throw IOException("This is not a PDF, or a picture that Android can read", e)
        }
    }

    private fun decode() = ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val longest = max(info.size.width, info.size.height)
        if (longest > MAX_SIDE) {
            val scale = MAX_SIDE.toFloat() / longest
            decoder.setTargetSize(max(1, (info.size.width * scale).toInt()), max(1, (info.size.height * scale).toInt()))
        }
    }

    override val pageCount = 1
    override fun size(page: Int) = bitmap.width.toFloat() to bitmap.height.toFloat()
    override fun needsMargin(page: Int) = true
    override fun draw(page: Int, bitmap: Bitmap, matrix: Matrix) =
        Canvas(bitmap).drawBitmap(this.bitmap, matrix, Paint(Paint.FILTER_BITMAP_FLAG))

    override fun release() {
        decoded?.recycle()
        decoded = null
    }

    override fun close() = release()

    private object Known : RuntimeException() {
        private fun readResolve(): Any = Known
    }

    private companion object {
        const val MAX_SIDE = 5000
    }
}

/** Several documents printed as one. Only one is kept in memory, since a photo can take 100 MB. */
class Documents(private val parts: List<Document>) : Document {
    private val pages = parts.flatMap { part -> (0 until part.pageCount).map { part to it } }
    override val pageCount = pages.size
    private var last: Document? = null

    private fun page(page: Int) = pages[page].also { (part, _) ->
        if (part !== last) last?.release()
        last = part
    }

    override fun size(page: Int) = page(page).let { (part, p) -> part.size(p) }
    override fun needsMargin(page: Int) = pages[page].let { (part, p) -> part.needsMargin(p) }
    override fun draw(page: Int, bitmap: Bitmap, matrix: Matrix) = page(page).let { (part, p) -> part.draw(p, bitmap, matrix) }
    override fun release() = parts.forEach { it.release() }
    override fun close() = parts.forEach { runCatching { it.close() } }
}

object Layout {
    private const val MARGIN = 18f

    /** Maps points on a document page to points on the paper: turned if needed, shrunk or grown, and centered. */
    fun place(document: Document, page: Int, paper: Paper, fit: Boolean): Matrix {
        val (w, h) = document.size(page)
        val paperW = paper.widthPt.toFloat()
        val paperH = paper.heightPt.toFloat()
        val turn = w > h
        val (tw, th) = if (turn) h to w else w to h
        val margin = document.needsMargin(page)
        val sameSize = abs(tw - paperW) < 6 && abs(th - paperH) < 6
        val scale = when {
            margin -> min((paperW - 2 * MARGIN) / tw, (paperH - 2 * MARGIN) / th)
            sameSize || !fit -> 1f
            else -> min(paperW / tw, paperH / th)
        }
        return Matrix().apply {
            postTranslate(-w / 2, -h / 2)
            if (turn) postRotate(90f)
            postScale(scale, scale)
            postTranslate(paperW / 2, paperH / 2)
        }
    }

    fun preview(document: Document, page: Int, paper: Paper, fit: Boolean, width: Int): Bitmap {
        val scale = width / paper.widthPt.toFloat()
        val bitmap = Bitmap.createBitmap(width, (paper.heightPt * scale).toInt(), Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.WHITE)
        document.draw(page, bitmap, place(document, page, paper, fit).apply { postScale(scale, scale) })
        return bitmap
    }
}

/** Draws pages in horizontal bands, since a whole page at 600 dpi would take about 140 MB. */
class BitmapSource(private val document: Document, private val paper: Paper, private val fit: Boolean) :
    PageSource, AutoCloseable {
    val pageCount get() = document.pageCount
    private var band: Bitmap? = null

    override fun open(page: Int, window: RasterWindow, flip: Flip, channels: Int): Rows {
        val bandHeight = min(BAND, window.height)
        val bitmap = band?.takeIf { it.width == window.width && it.height == bandHeight }
            ?: Bitmap.createBitmap(window.width, bandHeight, Bitmap.Config.ARGB_8888).also {
                band?.recycle()
                band = it
            }
        val matrix = Layout.place(document, page, paper, fit).apply {
            val paperBox = RectF(0f, 0f, paper.widthPt.toFloat(), paper.heightPt.toFloat())
            postScale(if (flip.x) -1f else 1f, if (flip.y) -1f else 1f, paperBox.centerX(), paperBox.centerY())
            postScale(window.dpi / 72f, window.dpi / 72f)
            postTranslate(-window.x.toFloat(), -window.y.toFloat())
        }
        val pixels = IntArray(window.width)
        var top = -1
        val drawn = Rows { y, row ->
            if (top < 0 || y >= top + bandHeight) {
                top = y
                bitmap.eraseColor(Color.WHITE)
                document.draw(page, bitmap, Matrix(matrix).apply { postTranslate(0f, -y.toFloat()) })
            }
            bitmap.getPixels(pixels, 0, window.width, 0, y - top, window.width, 1)
            if (channels == 1) {
                for (x in pixels.indices) {
                    val p = pixels[x]
                    row[x] = (((p shr 16 and 255) * 77 + (p shr 8 and 255) * 150 + (p and 255) * 29) shr 8).toByte()
                }
            } else {
                for (x in pixels.indices) {
                    val p = pixels[x]
                    row[x * 3] = (p shr 16).toByte()
                    row[x * 3 + 1] = (p shr 8).toByte()
                    row[x * 3 + 2] = p.toByte()
                }
            }
        }
        if (channels != 1) return drawn
        val samples = document.samples(page).mapNotNull { sample ->
            val box = RectF().also { matrix.mapRect(it, sample.area) }
            // Whole pixels inside the area, as far as the printer reaches.
            val left = max(0, ceil(box.left).toInt())
            val upper = max(0, ceil(box.top).toInt())
            val width = min(window.width, box.right.toInt()) - left
            val height = min(window.height, box.bottom.toInt()) - upper
            if (width > 0 && height > 0) DotSample(left, upper, width, height, sample.mode, sample.lightness) else null
        }
        return if (samples.isEmpty()) drawn else SampledRows(drawn, samples)
    }

    override fun close() {
        band?.recycle()
        document.close()
    }

    private companion object {
        const val BAND = 1024
    }
}

/** Files copied into the cache, so that they stay readable after the app that shared them is gone. */
class ImportedFiles(val name: String, private val files: List<File>, private val pdf: List<Boolean>) {
    fun open(): Document {
        val opened = mutableListOf<Document>()
        try {
            files.forEachIndexed { i, file ->
                opened += try {
                    if (pdf[i]) PdfDocument(file) else ImageDocument(file)
                } catch (e: IOException) {
                    throw if (files.size == 1) e else IOException("File ${i + 1} of ${files.size}: ${e.message}", e)
                }
            }
        } catch (e: Throwable) {
            opened.forEach { it.close() }
            throw e
        }
        return opened.singleOrNull() ?: Documents(opened)
    }

    fun delete() = files.forEach { it.delete() }

    companion object {
        fun import(context: Context, uris: List<Uri>): ImportedFiles {
            val resolver = context.contentResolver
            val files = mutableListOf<File>()
            try {
                val pdf = uris.map { uri ->
                    val file = newFile(context)
                    files += file
                    (resolver.openInputStream(uri) ?: throw IOException("Cannot read the file")).use { input ->
                        file.outputStream().use { input.copyTo(it) }
                    }
                    // Look at the content, as the declared type is often missing or wrong.
                    val head = file.inputStream().use { input -> ByteArray(1024).let { it.copyOf(max(0, input.read(it))) } }
                    String(head, Charsets.ISO_8859_1).contains("%PDF-")
                }
                val first = resolver.query(uris.first(), arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "Document"
                return ImportedFiles(if (uris.size > 1) "$first + ${uris.size - 1}" else first, files, pdf)
            } catch (e: Throwable) {
                files.forEach { it.delete() }
                throw e
            }
        }

        fun newFile(context: Context): File =
            File.createTempFile("print", null, File(context.cacheDir, "documents").apply { mkdirs() })

        /** Removes leftovers from a process that was killed. */
        fun clear(context: Context) = File(context.cacheDir, "documents").listFiles()?.forEach { it.delete() }
    }
}
