// SPDX-License-Identifier: GPL-3.0-or-later
package zone.ave.potg.core

import java.io.IOException
import java.io.OutputStream

/** Supplies pixels from the top row down. Rows hold one gray byte or three RGB bytes per pixel. */
fun interface Rows {
    fun read(y: Int, row: ByteArray)
}

/** Draws page [page] (zero-based) of the document as seen through [window]. */
fun interface PageSource {
    fun open(page: Int, window: RasterWindow, flip: Flip, channels: Int): Rows
}

class PrintCancelled : IOException("Canceled")

/** A page of the document could not be read or drawn. The job was closed properly, up to the page before it. */
class PageError(message: String, cause: Throwable) : IOException(message, cause)

/** Turns rows of pixels into a printer language. One instance handles one job. */
interface PageEncoder {
    val window: RasterWindow

    /** 1 for gray, 3 for RGB. */
    val channels: Int get() = 1
    val sheetBack: SheetBack

    fun begin(out: OutputStream, totalPages: Int)
    fun page(out: OutputStream, rows: Rows)
    fun end(out: OutputStream)

    /** Leaves the printer in a usable state after [Rows.read] threw in the middle of a page. */
    fun abortPage(out: OutputStream)

    /** Frees whatever the encoder holds. Always called, however the job ended. */
    fun close() = Unit
}

object RasterJob {
    /**
     * Writes a whole job. Copies are collated, and in duplex every copy starts on a new sheet.
     * If canceled, or if a page cannot be read, the job is closed properly so that the printer does not wait for more.
     */
    fun write(
        out: OutputStream,
        encoder: PageEncoder,
        source: PageSource,
        pages: List<Int>,
        options: PrintOptions,
        cancelled: () -> Boolean = { false },
        onPage: (done: Int, total: Int) -> Unit = { _, _ -> },
    ) {
        require(pages.isNotEmpty()) { "No pages to print" }
        val duplex = options.duplex != Duplex.NONE
        val padded: List<Int?> =
            if (duplex && options.copies > 1 && pages.size % 2 == 1) pages + null else pages
        val sequence = List(options.copies.coerceAtLeast(1)) { padded }.flatten()

        if (cancelled()) throw PrintCancelled()
        try {
            writePages(out, encoder, source, sequence, options, cancelled, onPage)
        } finally {
            encoder.close()
        }
    }

    private fun writePages(
        out: OutputStream,
        encoder: PageEncoder,
        source: PageSource,
        sequence: List<Int?>,
        options: PrintOptions,
        cancelled: () -> Boolean,
        onPage: (done: Int, total: Int) -> Unit,
    ) {
        val duplex = options.duplex != Duplex.NONE
        val blank = Rows { _, row -> row.fill(-1) }
        encoder.begin(out, sequence.size)
        sequence.forEachIndexed { index, page ->
            /** Runs [action], which must not touch the printer, and says which page it failed on. */
            fun <T> reading(action: () -> T): T = try {
                action()
            } catch (e: OutOfMemoryError) {
                throw PageError("Not enough memory. Try a lower quality.", e)
            } catch (e: Exception) {
                throw PageError("Page ${page!! + 1} cannot be read: ${e.message ?: e.javaClass.simpleName}", e)
            }
            if (cancelled()) finish(PrintCancelled(), out, encoder)
            onPage(index, sequence.size)
            val flip = if (duplex && index % 2 == 1) encoder.sheetBack.flip(options.duplex) else Flip.NONE
            val rows = if (page == null) blank else {
                try {
                    reading { source.open(page, encoder.window, flip, encoder.channels) }
                } catch (e: PageError) {
                    finish(e, out, encoder)
                }
            }
            var stoppedAtRow = false
            try {
                encoder.page(out) { y, row ->
                    if (cancelled()) {
                        stoppedAtRow = true
                        throw PrintCancelled()
                    }
                    try {
                        reading { rows.read(y, row) }
                    } catch (e: PageError) {
                        stoppedAtRow = true
                        throw e
                    }
                }
            } catch (e: IOException) {
                // Only tidy up if we stopped between rows. If the transport gave up, it is no use writing more.
                if (stoppedAtRow) finish(e, out, encoder) { encoder.abortPage(out) }
                throw e
            }
        }
        encoder.end(out)
        out.flush()
        onPage(sequence.size, sequence.size)
    }

    /** Ends a job early because of [reason]. */
    private fun finish(reason: IOException, out: OutputStream, encoder: PageEncoder, abort: () -> Unit = {}): Nothing {
        try {
            abort()
            encoder.end(out)
            out.flush()
        } catch (e: IOException) {
            reason.addSuppressed(e)
        }
        throw reason
    }
}

internal fun OutputStream.ascii(text: String) = write(text.toByteArray(Charsets.US_ASCII))

internal const val ESC = "\u001b"
internal const val UEL = "$ESC%-12345X"

internal fun pjlJobName(name: String) =
    name.map { if (it.code < 32 || it.code >= 127 || it == '"' || it == '\\') ' ' else it }
        .joinToString("").trim().ifEmpty { "potg" }.take(79)
