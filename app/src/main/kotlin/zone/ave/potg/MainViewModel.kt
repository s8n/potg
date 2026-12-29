// SPDX-License-Identifier: GPL-3.0-or-later
package zone.ave.potg

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.hardware.usb.UsbManager
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import zone.ave.potg.core.Driver
import zone.ave.potg.core.DriverChoice
import zone.ave.potg.core.Drivers
import zone.ave.potg.core.Duplex
import zone.ave.potg.core.MediaType
import zone.ave.potg.core.Paper
import zone.ave.potg.core.PrintOptions
import zone.ave.potg.core.PrinterModel
import zone.ave.potg.core.Tray
import zone.ave.potg.core.parsePageRange

data class UiState(
    val printers: List<Printer> = emptyList(),
    val selected: String? = null,
    /** Printers seen on the network, including those that have been added. */
    val found: List<NetworkPrinter> = emptyList(),
    val contacting: Boolean = false,
    val models: List<PrinterModel> = emptyList(),
    val trays: List<Tray> = listOf(Tray.AUTO),
    val mediaTypes: List<MediaType> = listOf(MediaType.PLAIN),
    val options: PrintOptions = PrintOptions(),
    val fit: Boolean = true,
    val range: String = "",
    /** Set when files are opened, until the app has gone to the print screen. */
    val opening: Boolean = false,
    /** Whether files are being read, while the last document is still there. */
    val loading: Boolean = false,
    val documentName: String? = null,
    /** Whether the document is the test page, which shows the printer and the options and so changes with them. */
    val testPage: Boolean = false,
    val pageCount: Int = 0,
    val previewPage: Int = 0,
    val preview: Bitmap? = null,
    val message: String? = null,
    /** A printer that was just added, until the screen has reacted to it. */
    val added: String? = null,
    val wallpaperColors: Boolean = false,
) {
    val printer get() = printers.firstOrNull { it.key == selected }
    val hasColor get() = printer?.hasColor ?: (selected != FILE_PRINTER)

    /** Whether pages will come out without color, so that the preview should not have any either. */
    val isGray get() = !options.color || !hasColor
    val nearby get() = found.filter { new -> printers.none { it.key == new.key } }
    val pages get() = parsePageRange(range, pageCount)
}

class MainViewModel(private val app: Application) : AndroidViewModel(app) {
    val state = MutableStateFlow(UiState(options = Settings.load(app), wallpaperColors = Settings.wallpaperColors(app)))
    private val documentLock = Mutex()
    private var files: ImportedFiles? = null
    private var document: Document? = null
    private var previewJob: Job? = null
    private var openJob: Job? = null

    /** The printer that was chosen last, which may be unplugged at the moment. */
    @Volatile private var chosen: String? = null
    private var discovery: NetworkDiscovery? = null

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = refreshPrinters()
    }

    init {
        if (PrintJobs.isIdle()) ImportedFiles.clear(app)
        app.registerReceiver(usbReceiver, IntentFilter(UsbManager.ACTION_USB_DEVICE_ATTACHED).apply {
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        })
        // A job may have got permission to use a printer, or found out what it is.
        viewModelScope.launch {
            PrintJobs.state.map { job -> job?.takeIf { it.result != null }?.id }.distinctUntilChanged().collect { if (it != null) refreshPrinters() }
        }
    }

    override fun onCleared() {
        stopDiscovery()
        app.unregisterReceiver(usbReceiver)
        // A preview may still be drawing, and viewModelScope is gone by now.
        CoroutineScope(Dispatchers.IO).launch {
            documentLock.withLock {
                runCatching { document?.close() }
                document = null
                if (PrintJobs.isIdle()) files?.delete()
            }
        }
    }

    fun startDiscovery() {
        if (discovery != null) return
        // The phone may be on another network than last time.
        state.update { it.copy(found = emptyList()) }
        discovery = NetworkDiscovery(app) { found ->
            state.update { it.copy(found = found) }
            viewModelScope.launch(Dispatchers.IO) { if (NetworkPrinters.complete(app, found)) loadPrinters() }
        }.also { it.start() }
    }

    fun stopDiscovery() {
        discovery?.stop()
        discovery = null
    }

    fun refreshPrinters() {
        viewModelScope.launch(Dispatchers.IO) {
            val printers = loadPrinters()
            // Ask printers we may already talk to what they are.
            for (printer in printers) {
                if (printer.permitted && printer.deviceId == null && printer.link is Link.Usb && PrintJobs.isIdle()) identify(printer, false)
            }
        }
    }

    private fun loadPrinters(select: String? = null): List<Printer> {
        val printers = Printers.list(app)
        val drivers = Catalog.drivers(app)
        if (select != null) chosen = select
        state.update { s ->
            val wanted = chosen
            val keep = wanted?.takeIf { key -> printers.any { it.key == key } || (BuildConfig.DEBUG && key == FILE_PRINTER) }
            s.copy(
                printers = printers,
                selected = keep ?: printers.firstOrNull()?.key,
                models = drivers.models,
            ).suitOptions(drivers)
        }
        if (state.value.testPage) drawPreview()
        return printers
    }

    /** Offers what the printer's driver can do, and drops choices that it cannot. */
    private fun UiState.suitOptions(drivers: Drivers): UiState {
        val driver = printer?.driver ?: DriverChoice(Driver.HBP).takeIf { selected == FILE_PRINTER }
        val trays = drivers.trays(driver)
        val types = drivers.mediaTypes(driver)
        return copy(
            trays = trays, mediaTypes = types,
            options = options.copy(
                tray = options.tray.takeIf { it in trays } ?: Tray.AUTO,
                mediaType = options.mediaType.takeIf { it in types } ?: MediaType.PLAIN,
            ),
        )
    }

    fun identify(printer: Printer, askPermission: Boolean = true) = viewModelScope.launch(Dispatchers.IO) {
        val device = (printer.link as? Link.Usb)?.device ?: return@launch
        if (askPermission) clearMessage()
        val error = try {
            if (askPermission && !UsbPrinters.ensurePermission(app, device)) "No permission to use the printer"
            else {
                UsbPrinters.identify(app, device)
                null
            }
        } catch (e: Exception) {
            e.message
        }
        loadPrinters()
        if (error != null) state.update { it.copy(message = error) }
    }

    fun select(key: String) {
        viewModelScope.launch(Dispatchers.IO) { loadPrinters(select = key) }
    }

    fun setDriver(printer: Printer, driver: DriverChoice?) {
        viewModelScope.launch(Dispatchers.IO) {
            Printers.setDriver(app, printer.key, driver)
            loadPrinters()
        }
    }

    fun setLightness(printer: Printer, value: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            Printers.setLightness(app, printer.key, value)
            loadPrinters()
        }
    }

    fun addNearby(printer: NetworkPrinter) {
        viewModelScope.launch(Dispatchers.IO) {
            // More may be known about it than when the button was drawn.
            NetworkPrinters.save(app, state.value.found.firstOrNull { it.key == printer.key } ?: printer)
            loadPrinters(select = printer.key)
            state.update { it.copy(added = printer.key) }
        }
    }

    fun addAddress(address: String) {
        state.update { it.copy(contacting = true, message = null) }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val printer = NetworkPrinters.fromAddress(app, address)
                NetworkPrinters.save(app, printer)
                loadPrinters(select = printer.key)
                state.update { it.copy(added = printer.key) }
            } catch (e: Exception) {
                state.update { it.copy(message = e.message) }
            }
            state.update { it.copy(contacting = false) }
        }
    }

    fun forget(printer: Printer) {
        viewModelScope.launch(Dispatchers.IO) {
            NetworkPrinters.forget(app, printer.key)
            loadPrinters()
        }
    }

    fun setOptions(options: PrintOptions) {
        val redraw = options.paper != state.value.options.paper || state.value.testPage
        Settings.save(app, options)
        state.update { it.copy(options = options) }
        if (redraw) drawPreview()
    }

    fun setFit(fit: Boolean) {
        state.update { it.copy(fit = fit) }
        drawPreview()
    }

    fun setRange(range: String) = state.update { it.copy(range = range) }
    fun clearAdded() = state.update { it.copy(added = null) }

    fun setWallpaperColors(on: Boolean) {
        Settings.setWallpaperColors(app, on)
        state.update { it.copy(wallpaperColors = on) }
    }

    fun clearMessage() = state.update { it.copy(message = null) }

    fun showPage(page: Int) {
        state.update { it.copy(previewPage = page.coerceIn(0, maxOf(0, it.pageCount - 1))) }
        drawPreview()
    }

    fun clearOpening() = state.update { it.copy(opening = false) }

    fun open(uris: List<Uri>) {
        if (uris.isEmpty()) return
        state.update { it.copy(opening = true, loading = true, message = null) }
        // Reading a large file takes a while, and only the last one that was opened counts.
        openJob?.cancel()
        openJob = viewModelScope.launch {
            val error = withContext(Dispatchers.IO) {
                try {
                    val imported = ImportedFiles.import(app, uris)
                    val opened = try {
                        imported.open().also { it.size(0) }
                    } catch (e: Throwable) {
                        imported.delete()
                        throw e
                    }
                    try {
                        documentLock.withLock {
                            ensureActive()
                            val old = document
                            document = opened
                            runCatching { old?.close() }
                            // A job may still be reading the old files; those are cleared on the next start.
                            if (PrintJobs.isIdle()) files?.delete()
                            files = imported
                        }
                    } catch (e: CancellationException) {
                        opened.close()
                        imported.delete()
                        throw e
                    }
                    state.update {
                        it.copy(
                            documentName = imported.name, testPage = false, pageCount = opened.pageCount, previewPage = 0, preview = null, range = "",
                            options = it.options.copy(copies = 1),
                        )
                    }
                    null
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    "Cannot open this file: ${e.message}"
                }
            }
            state.update { it.copy(loading = false, message = error ?: it.message) }
            if (error == null) drawPreview()
        }
    }

    fun openTestPage() = replaceDocument {
        it.copy(documentName = "Test page", testPage = true, pageCount = 1, options = it.options.copy(copies = 1))
    }

    /** Goes back to having nothing to print. */
    fun closeDocument() = replaceDocument { it.copy(documentName = null, testPage = false, pageCount = 0) }

    /** Lets go of any opened files. */
    private fun replaceDocument(change: (UiState) -> UiState) {
        val opening = openJob
        openJob = viewModelScope.launch(Dispatchers.IO) {
            opening?.cancelAndJoin()
            previewJob?.cancelAndJoin()
            documentLock.withLock {
                runCatching { document?.close() }
                document = null
                // A job may still be reading them; if so, they are cleared on the next start.
                if (PrintJobs.isIdle()) files?.delete()
                files = null
                state.update { change(it.copy(previewPage = 0, preview = null, range = "", loading = false, message = null)) }
            }
            if (state.value.testPage) drawPreview()
        }
    }

    private fun drawPreview() {
        previewJob?.cancel()
        previewJob = viewModelScope.launch(Dispatchers.IO) {
            documentLock.withLock {
                val s = state.value
                val document = (if (s.testPage) testPage(s) else document) ?: return@withLock
                val bitmap = runCatching { Layout.preview(document, s.previewPage, s.options.paper, s.fit, 720) }
                state.update { it.copy(preview = bitmap.getOrNull(), message = bitmap.exceptionOrNull()?.message ?: it.message) }
            }
        }
    }

    fun print() {
        val s = state.value
        if (s.loading) return
        val key = s.selected ?: return
        if (s.testPage) {
            submit(key, s.options.copy(jobName = "PrintOnTheGo test page"), null, s.preview) { testPage(s) }
            return
        }
        val files = files ?: return
        submit(key, s.options.copy(jobName = files.name), s.pages, s.preview) { files.open() }
    }

    /** Blocks, as asking a driver what it can do may start a program. */
    private fun testPage(s: UiState): TestPage {
        val printer = s.printer
        val options = s.options
        val paper = options.paper
        // Output to a file is for HBP.
        val driver = if (s.selected == FILE_PRINTER) DriverChoice(Driver.HBP) else printer?.driver
        val limits = if (driver == null) "Unknown" else runCatching { PrintJobs.printableArea(app, printer, options) }.fold({ area ->
            // The driver sends whole pages, and the printer leaves out what it cannot reach.
            if (area == null) "Decided by the printer" else {
                fun mm(pixels: Int) = "%.1f".format(pixels * 25.4 / area.dpi)
                "${mm(area.x)} × ${mm(area.y)} to ${mm(area.x + area.width)} × ${mm(area.y + area.height)} mm"
            }
        }, { "Unknown" })
        val lightness = printer?.lightness ?: options.lightness
        val makesDots = Catalog.drivers(app).makesDots(driver, options)
        val page = listOf(
            "Paper" to paper.label,
            "Size" to "%.0f × %.0f mm (%.2f × %.2f in)".format(
                paper.widthPt / 72 * 25.4, paper.heightPt / 72 * 25.4, paper.widthPt / 72, paper.heightPt / 72,
            ),
            "Media limits" to limits,
            "Resolution" to "${options.dpi} dpi, if supported",
            "Grays" to if (!makesDots) "Decided by the driver or printer" else {
                options.halftone.label + if (lightness == 0) "" else ", " + lightnessLabel(lightness).lowercase()
            },
        )
        val about = listOf(
            "Name" to (printer?.name ?: if (s.selected == FILE_PRINTER) "File" else "None"),
            "Make and model" to (printer?.deviceId?.makeAndModel ?: "Not reported"),
            "Connection" to when (printer?.link) {
                is Link.Usb -> "USB"
                is Link.Network -> "Network"
                null -> "None"
            },
            "Driver" to (driver?.label ?: "None"),
            "Printed" to DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date()),
        )
        return TestPage(paper, page, about, if (makesDots) options.halftone to lightness else null)
    }

    private fun submit(key: String, options: PrintOptions, pages: List<Int>?, preview: Bitmap?, document: () -> Document) {
        val s = state.value
        val printer = s.printers.firstOrNull { it.key == key }
        viewModelScope.launch {
            // The foreground service may only start once we have access to the printer.
            val device = (printer?.link as? Link.Usb)?.device
            if (device != null && !withContext(Dispatchers.IO) { UsbPrinters.ensurePermission(app, device) }) {
                state.update { it.copy(message = "No permission to use the printer") }
                return@launch
            }
            clearMessage()
            PrintJobs.submit(app, key, options, s.fit, pages, OwnJob(printer?.name ?: "File", preview, s.isGray), document = document)
            if (printer != null) PrintJobService.start(app)
        }
    }
}
