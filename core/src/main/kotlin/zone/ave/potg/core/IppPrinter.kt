// SPDX-License-Identifier: GPL-3.0-or-later
package zone.ave.potg.core

import java.io.IOException
import kotlin.math.abs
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

        if (!takes(options.paper, printer.strings("media-supported"))) {
            throw IOException("The printer does not take ${options.paper.label} paper")
        }
        val mediaSource = options.tray.takeIf { it != Tray.AUTO }?.let {
            choose("tray \"${it.label}\"", it.ipp, printer.strings("media-source-supported"))
        }
        val mediaType = options.mediaType.takeIf { it != MediaType.PLAIN }?.let {
            choose("paper type \"${it.label}\"", it.ipp, printer.strings("media-type-supported"))
        }

        var stopped: IOException? = null
        var complete = false
        val job = try {
            client.request(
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
                                // In hundredths of a millimeter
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
                    // Pages already have the size of the paper. Some printers would shrink them to fit inside their margins.
                    if ("none" in printer.strings("print-scaling-supported")) keywords("print-scaling", "none")
                },
                document = {
                    try {
                        RasterJob.write(it, encoder, source, pages, options, cancelled, onPage)
                    } catch (e: PrintCancelled) {
                        // Finish the HTTP request, or the printer would wait for the rest of it. Then cancel the job.
                        stopped = e
                    } catch (e: PageError) {
                        stopped = e
                    }
                    complete = true
                },
            )
        } catch (e: ConnectionLost) {
            stopped?.let { throw it }
            if (!complete) throw e
            throw IOException("The connection broke before the printer confirmed the job. Check if it printed before you try again.", e)
        }
        val id = job.int("job-id")
        stopped?.let {
            if (id != null) client.request(IppClient.CANCEL_JOB, { integer("job-id", id) })
            throw it
        }
        if (!job.ok) throw IOException("The printer rejected the job (IPP status ${hex(job.status)})")
        if (id == null) return
        waitFor(id, cancelled, onStatus, pollMillis)
    }

    /**
     * Whether a paper size is among the names in media-supported, which end in the size, such as
     * iso_a4_210x297mm. Some printers take any size up to the one in custom_max. Older names say nothing.
     */
    private fun takes(paper: Paper, names: List<String>): Boolean {
        val width = paper.widthPt / 72 * 25.4
        val height = paper.heightPt / 72 * 25.4
        val sizes = names.mapNotNull { name ->
            val (w, h, unit) = SIZE.find(name)?.destructured ?: return@mapNotNull null
            val scale = if (unit == "in") 25.4 else 1.0
            Triple(name, w.toDouble() * scale, h.toDouble() * scale)
        }
        return sizes.isEmpty() || sizes.any { (name, w, h) ->
            if (name.startsWith("custom_max")) width <= w + 2 && height <= h + 2 else abs(width - w) < 2 && abs(height - h) < 2
        }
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
        var failures = 0
        /** The printer has the whole job by now, so losing touch with it does not mean that printing failed. */
        fun ask(request: () -> IppResponse): IppResponse? = try {
            request().also { failures = 0 }
        } catch (e: PrintCancelled) {
            throw e
        } catch (_: IOException) {
            failures++
            null
        }
        while (failures < 3) {
            if (cancelled()) {
                client.request(IppClient.CANCEL_JOB, { integer("job-id", id) })
                throw PrintCancelled()
            }
            val job = ask { client.request(IppClient.GET_JOB_ATTRIBUTES, { integer("job-id", id) }) }
            if (job == null) {
                Thread.sleep(pollMillis)
                continue
            }
            // Some printers forget a job as soon as it is done.
            if (!job.ok) return
            when (job.int("job-state")) {
                7 -> throw if (cancelled()) PrintCancelled() else
                    IOException("The job was canceled at the printer" + reasons(job.strings("job-state-reasons").filter { it !in CANCEL_REASONS }))
                8 -> throw IOException("The printer aborted the job" + reasons(job.strings("job-state-reasons")))
                9, null -> return
            }
            val printer = ask {
                client.request(IppClient.GET_PRINTER_ATTRIBUTES, {
                    keywords("requested-attributes", "printer-state", "printer-state-reasons")
                })
            }
            if (printer != null) onStatus(reasons(printer.strings("printer-state-reasons")).removePrefix(": "))
            Thread.sleep(pollMillis)
        }
    }

    private fun reasons(keywords: List<String>) =
        keywords.filter { it != "none" }.joinToString(", ") { it.removeSuffix("-error").removeSuffix("-warning").removeSuffix("-report").replace('-', ' ') }
            .let { if (it.isEmpty()) "" else ": $it" }

    private fun hex(status: Int) = "0x%04x".format(status)

    private companion object {
        val SIZE = Regex("""_(\d+(?:\.\d+)?)x(\d+(?:\.\d+)?)(mm|in)$""")

        /** These only repeat that the job was canceled. */
        val CANCEL_REASONS = setOf("job-canceled-by-user", "job-canceled-by-operator", "job-canceled-at-device", "processing-to-stop-point")
    }
}
