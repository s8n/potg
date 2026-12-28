// SPDX-License-Identifier: GPL-3.0-or-later
package zone.ave.potg

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbManager
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.print.PrintAttributes
import android.print.PrintAttributes.Margins
import android.print.PrintAttributes.MediaSize
import android.print.PrintAttributes.Resolution
import android.print.PrinterCapabilitiesInfo
import android.print.PrinterId
import android.print.PrinterInfo
import android.printservice.PrintJob
import android.printservice.PrintService
import android.printservice.PrinterDiscoverySession
import kotlin.concurrent.thread
import kotlin.math.abs
import zone.ave.potg.core.Driver
import zone.ave.potg.core.Duplex
import zone.ave.potg.core.Paper
import zone.ave.potg.core.PrintOptions
import zone.ave.potg.core.UrfCapabilities

/** Makes printers available in Android's own print dialog. */
class PotgPrintService : PrintService() {
    private val main = Handler(Looper.getMainLooper())
    private val running = HashMap<android.print.PrintJobId, PrintJobs.Job>()

    override fun onCreatePrinterDiscoverySession(): PrinterDiscoverySession = Session()

    override fun onRequestCancelPrintJob(printJob: PrintJob) {
        val job = running[printJob.id]
        if (job != null) job.cancel() else printJob.cancel()
    }

    override fun onPrintJobQueued(printJob: PrintJob) {
        val info = printJob.info
        val printer = info.printerId?.localId
        val data = printJob.document.data
        if (printer == null || data == null || !printJob.start()) {
            data?.close()
            printJob.fail("The print job has no document")
            return
        }
        val attributes = info.attributes
        val options = PrintOptions(
            paper = attributes.mediaSize?.let(::paperFor) ?: Settings.defaultPaper(),
            dpi = attributes.resolution?.horizontalDpi ?: 600,
            duplex = when (attributes.duplexMode) {
                PrintAttributes.DUPLEX_MODE_LONG_EDGE -> Duplex.LONG_EDGE
                PrintAttributes.DUPLEX_MODE_SHORT_EDGE -> Duplex.SHORT_EDGE
                else -> Duplex.NONE
            },
            copies = info.copies,
            color = attributes.colorMode == PrintAttributes.COLOR_MODE_COLOR,
            tonerSave = Settings.tonerSave(this),
            halftone = Settings.halftone(this),
            jobName = info.label,
        )
        val file = ImportedFiles.newFile(this)
        running[printJob.id] = PrintJobs.submit(
            this, printer, options, fit = false, pages = null,
            onFinished = { state ->
                file.delete()
                main.post {
                    running.remove(printJob.id)
                    when (state.result) {
                        JobState.Result.DONE -> printJob.complete()
                        JobState.Result.CANCELLED -> printJob.cancel()
                        else -> printJob.fail(state.describe())
                    }
                }
            },
        ) {
            ParcelFileDescriptor.AutoCloseInputStream(data).use { input -> file.outputStream().use { input.copyTo(it) } }
            PdfDocument(file)
        }
    }

    private fun paperFor(size: MediaSize): Paper {
        val portrait = size.asPortrait()
        // MediaSize is in thousandths of an inch.
        fun distance(paper: Paper) =
            abs(paper.widthPt - portrait.widthMils * 0.072) + abs(paper.heightPt - portrait.heightMils * 0.072)
        return Paper.entries.minBy(::distance)
    }

    private inner class Session : PrinterDiscoverySession() {
        private val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = refresh()
        }
        private var listening = false
        private var destroyed = false

        override fun onStartPrinterDiscovery(priorityList: List<PrinterId>) {
            if (!listening) {
                listening = true
                registerReceiver(receiver, IntentFilter(UsbManager.ACTION_USB_DEVICE_ATTACHED).apply {
                    addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
                })
            }
            refresh()
        }

        override fun onStopPrinterDiscovery() {
            if (listening) unregisterReceiver(receiver)
            listening = false
        }

        override fun onValidatePrinters(printerIds: List<PrinterId>) = refresh()
        override fun onStartPrinterStateTracking(printerId: PrinterId) = refresh()
        override fun onStopPrinterStateTracking(printerId: PrinterId) = Unit
        override fun onDestroy() {
            destroyed = true
            onStopPrinterDiscovery()
        }

        /** Listing printers reads files, so it happens on another thread. */
        private fun refresh() {
            thread(name = "list printers") {
                val list = Printers.list(this@PotgPrintService)
                main.post { if (!destroyed) show(list) }
            }
        }

        private fun show(list: List<Printer>) {
            val found = list.map(::describe).toMutableList()
            if (BuildConfig.DEBUG) {
                val id = generatePrinterId(FILE_PRINTER)
                found += PrinterInfo.Builder(id, "File (debug)", PrinterInfo.STATUS_IDLE)
                    .setCapabilities(capabilities(id, color = false, duplex = true)).build()
            }
            val ids = found.map { it.id }.toSet()
            removePrinters(printers.map { it.id }.filter { it !in ids })
            addPrinters(found)
        }

        private fun describe(printer: Printer): PrinterInfo {
            val id = generatePrinterId(printer.key)
            val urf = UrfCapabilities(printer.deviceId?.urf)
            val color = when (printer.driver?.driver) {
                Driver.HBP, Driver.PCL5, Driver.CAPT, Driver.FOO2ZJS, null -> false
                Driver.URF, Driver.IPP -> printer.deviceId?.urf == null || urf.color
                Driver.ESCPR, Driver.HPLIP, Driver.GUTENPRINT, Driver.POSTSCRIPT -> true
            }
            val duplex = printer.deviceId?.urf == null || urf.duplex
            return PrinterInfo.Builder(id, printer.name, PrinterInfo.STATUS_IDLE)
                .setDescription(printer.where)
                .setCapabilities(capabilities(id, color, duplex))
                .build()
        }

        private fun capabilities(id: PrinterId, color: Boolean, duplex: Boolean): PrinterCapabilitiesInfo {
            val sizes = mapOf(
                Paper.A4 to MediaSize.ISO_A4, Paper.A5 to MediaSize.ISO_A5, Paper.A6 to MediaSize.ISO_A6,
                Paper.B5 to MediaSize.JIS_B5, Paper.LETTER to MediaSize.NA_LETTER, Paper.LEGAL to MediaSize.NA_LEGAL,
                Paper.C5 to MediaSize.ISO_C5,
            )
            val default = Settings.paper(this@PotgPrintService)
            return PrinterCapabilitiesInfo.Builder(id).apply {
                sizes.forEach { (paper, size) -> addMediaSize(size, paper == default) }
                if (default !in sizes) addMediaSize(MediaSize.ISO_A4, true)
                addResolution(Resolution("600", "600 dpi", 600, 600), true)
                addResolution(Resolution("300", "300 dpi", 300, 300), false)
                setMinMargins(Margins(170, 230, 170, 170))
                setColorModes(
                    PrintAttributes.COLOR_MODE_MONOCHROME or if (color) PrintAttributes.COLOR_MODE_COLOR else 0,
                    if (color) PrintAttributes.COLOR_MODE_COLOR else PrintAttributes.COLOR_MODE_MONOCHROME,
                )
                setDuplexModes(
                    PrintAttributes.DUPLEX_MODE_NONE or
                        if (duplex) PrintAttributes.DUPLEX_MODE_LONG_EDGE or PrintAttributes.DUPLEX_MODE_SHORT_EDGE else 0,
                    PrintAttributes.DUPLEX_MODE_NONE,
                )
            }.build()
        }
    }
}
