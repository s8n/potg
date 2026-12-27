// SPDX-License-Identifier: GPL-3.0-or-later
package zone.ave.potg.core

import java.io.IOException
import kotlin.math.roundToInt

/** Prints one job to an IPP printer and waits until the printer says how it went. */
class IppPrinter(private val client: IppClient) {
    fun print(
        source: PageSource,
        pages: List<Int>,
        requested: PrintOptions,
        cancelled: () -> Boolean = { false },
        onPage: (done: Int, total: Int) -> Unit = { _, _ -> },
        onStatus: (String) -> Unit = {},
        pollMillis: Long = 1000,
    ) {
        val printer = client.request(IppClient.GET_PRINTER_ATTRIBUTES)
        if (!printer.ok) throw IOException("The printer did not describe itself (IPP status ${hex(printer.status)})")

        val sides = printer.strings("sides-supported")
        val options = if (requested.duplex.ipp in sides) requested else requested.copy(duplex = Duplex.NONE)
        val (encoder, format) = encoderFor(printer, options)

        val mediaSource = options.tray.takeIf { it != Tray.AUTO }?.let {
            choose("tray \"${it.label}\"", it.ipp, printer.strings("media-source-supported"))
        }
        val mediaType = options.mediaType.takeIf { it != MediaType.PLAIN }?.let {
            choose("paper type \"${it.label}\"", it.ipp, printer.strings("media-type-supported"))
        }

        var stopped = false
        val job = client.request(
            IppClient.PRINT_JOB,
            operationAttributes = {
                name("job-name", options.jobName.take(80))
                mimeType("document-format", format)
            },
            jobAttributes = {
                if (mediaSource == null && mediaType == null) {
                    keywords("media", options.paper.pwg)
                } else {
                    collection("media-col") {
                        collection("media-size") {
                            // In hundredths of a millimetre
                            integer("x-dimension", (options.paper.widthPt / 72 * 2540).roundToInt())
                            integer("y-dimension", (options.paper.heightPt / 72 * 2540).roundToInt())
                        }
                        mediaSource?.let { keyword("media-source", it) }
                        mediaType?.let { keyword("media-type", it) }
                    }
                }
                if (sides.isNotEmpty()) keywords("sides", options.duplex.ipp)
                if (printer.strings("print-color-mode-supported").isNotEmpty()) {
                    keywords("print-color-mode", if (encoder.channels == 3) "color" else "monochrome")
                }
            },
            document = {
                try {
                    RasterJob.write(it, encoder, source, pages, options, cancelled, onPage)
                } catch (_: PrintCancelled) {
                    // Finish the HTTP request, or the printer would wait for the rest of it. Then cancel the job.
                    stopped = true
                }
            },
        )
        val id = job.int("job-id")
        if (stopped) {
            if (id != null) client.request(IppClient.CANCEL_JOB, { integer("job-id", id) })
            throw PrintCancelled()
        }
        if (!job.ok) throw IOException("The printer rejected the job (IPP status ${hex(job.status)})")
        if (id == null) return
        waitFor(id, cancelled, onStatus, pollMillis)
    }

    /** Printing on the wrong paper is worse than not printing, so an unknown tray or type is an error. */
    private fun choose(what: String, names: List<String>, supported: List<String>) =
        names.firstOrNull { it in supported } ?: throw IOException("The printer has no $what")

    private fun encoderFor(printer: IppResponse, options: PrintOptions): Pair<PageEncoder, String> {
        val formats = printer.strings("document-format-supported")
        return when {
            "image/urf" in formats -> {
                val urf = UrfCapabilities(printer.strings("urf-supported").joinToString(","))
                val dpi = pickResolution(options.dpi, urf.resolutions)
                val color = urf.color && (options.color || !urf.gray)
                UrfEncoder(options.copy(dpi = dpi), color, urf.sheetBack, raw = false) to "image/urf"
            }
            "image/pwg-raster" in formats -> {
                val types = printer.strings("pwg-raster-document-type-supported")
                val dpi = pickResolution(options.dpi, printer.resolutions("pwg-raster-document-resolution-supported"))
                val color = "srgb_8" in types && (options.color || "sgray_8" !in types)
                val back = SheetBack.fromPwg(printer.string("pwg-raster-document-sheet-back"))
                PwgEncoder(options.copy(dpi = dpi), color, back) to "image/pwg-raster"
            }
            else -> throw IOException("The printer accepts neither AirPrint nor PWG raster")
        }
    }

    private fun waitFor(id: Int, cancelled: () -> Boolean, onStatus: (String) -> Unit, pollMillis: Long) {
        while (true) {
            if (cancelled()) {
                client.request(IppClient.CANCEL_JOB, { integer("job-id", id) })
                throw PrintCancelled()
            }
            val job = client.request(IppClient.GET_JOB_ATTRIBUTES, { integer("job-id", id) })
            // Some printers forget a job as soon as it is done.
            if (!job.ok) return
            when (job.int("job-state")) {
                7 -> throw PrintCancelled()
                8 -> throw IOException("The printer aborted the job" + reasons(job.strings("job-state-reasons")))
                9, null -> return
            }
            val printer = client.request(IppClient.GET_PRINTER_ATTRIBUTES, {
                keywords("requested-attributes", "printer-state", "printer-state-reasons")
            })
            onStatus(reasons(printer.strings("printer-state-reasons")).removePrefix(": "))
            Thread.sleep(pollMillis)
        }
    }

    private fun reasons(keywords: List<String>) =
        keywords.filter { it != "none" }.joinToString(", ") { it.removeSuffix("-error").removeSuffix("-warning").removeSuffix("-report").replace('-', ' ') }
            .let { if (it.isEmpty()) "" else ": $it" }

    private fun hex(status: Int) = "0x%04x".format(status)
}
