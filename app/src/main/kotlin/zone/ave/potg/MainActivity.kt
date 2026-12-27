// SPDX-License-Identifier: GPL-3.0-or-later
package zone.ave.potg

import android.Manifest
import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import zone.ave.potg.core.Driver
import zone.ave.potg.core.DriverChoice
import zone.ave.potg.core.Drivers
import zone.ave.potg.core.Duplex
import zone.ave.potg.core.Halftone
import zone.ave.potg.core.MediaType
import zone.ave.potg.core.Paper
import zone.ave.potg.core.PrintOptions
import zone.ave.potg.core.PrinterModel
import zone.ave.potg.core.Tray
import zone.ave.potg.core.parsePageRange

data class UiState(
    val printers: List<Printer> = emptyList(),
    val selected: String? = null,
    /** Printers seen on the network that have not been added. */
    val nearby: List<NetworkPrinter> = emptyList(),
    val contacting: Boolean = false,
    val models: List<PrinterModel> = emptyList(),
    val trays: List<Tray> = listOf(Tray.AUTO),
    val mediaTypes: List<MediaType> = listOf(MediaType.PLAIN),
    val options: PrintOptions = PrintOptions(),
    val fit: Boolean = true,
    val range: String = "",
    val documentName: String? = null,
    val pageCount: Int = 0,
    val previewPage: Int = 0,
    val preview: Bitmap? = null,
    val message: String? = null,
) {
    val printer get() = printers.firstOrNull { it.key == selected }
    val pages get() = parsePageRange(range, pageCount)
}

class MainViewModel(private val app: Application) : AndroidViewModel(app) {
    val state = MutableStateFlow(UiState(options = Settings.load(app)))
    private val documentLock = Mutex()
    private var files: ImportedFiles? = null
    private var document: Document? = null
    private var previewJob: Job? = null
    private var discovery: NetworkDiscovery? = null

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = refreshPrinters()
    }

    init {
        if (PrintJobs.isIdle()) ImportedFiles.clear(app)
        app.registerReceiver(usbReceiver, IntentFilter(UsbManager.ACTION_USB_DEVICE_ATTACHED).apply {
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        })
    }

    override fun onCleared() {
        stopDiscovery()
        app.unregisterReceiver(usbReceiver)
        document?.close()
        if (PrintJobs.isIdle()) files?.delete()
    }

    fun startDiscovery() {
        if (discovery != null) return
        discovery = NetworkDiscovery(app) { found ->
            state.update { s -> s.copy(nearby = found.filter { new -> s.printers.none { it.key == new.key } }) }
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
        state.update { s ->
            val wanted = select ?: s.selected
            val keep = wanted?.takeIf { key -> printers.any { it.key == key } || (BuildConfig.DEBUG && key == FILE_PRINTER) }
            s.copy(
                printers = printers,
                selected = keep ?: printers.firstOrNull()?.key,
                nearby = s.nearby.filter { new -> printers.none { it.key == new.key } },
                models = drivers.models,
            ).suitOptions(drivers)
        }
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

    fun addNearby(printer: NetworkPrinter) {
        viewModelScope.launch(Dispatchers.IO) {
            NetworkPrinters.save(app, printer)
            loadPrinters(select = printer.key)
        }
    }

    fun addAddress(address: String) {
        state.update { it.copy(contacting = true, message = null) }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val printer = NetworkPrinters.fromAddress(app, address)
                NetworkPrinters.save(app, printer)
                loadPrinters(select = printer.key)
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
        val redraw = options.paper != state.value.options.paper
        Settings.save(app, options)
        state.update { it.copy(options = options) }
        if (redraw) drawPreview()
    }

    fun setFit(fit: Boolean) {
        state.update { it.copy(fit = fit) }
        drawPreview()
    }

    fun setRange(range: String) = state.update { it.copy(range = range) }
    fun clearMessage() = state.update { it.copy(message = null) }

    fun showPage(page: Int) {
        state.update { it.copy(previewPage = page.coerceIn(0, maxOf(0, it.pageCount - 1))) }
        drawPreview()
    }

    fun open(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            val error = withContext(Dispatchers.IO) {
                try {
                    val imported = ImportedFiles.import(app, uris)
                    val opened = try {
                        imported.open().also { it.size(0) }
                    } catch (e: Throwable) {
                        imported.delete()
                        throw e
                    }
                    documentLock.withLock {
                        document?.close()
                        // A job may still be reading the old files; those are cleared on the next start.
                        if (PrintJobs.isIdle()) files?.delete()
                        files = imported
                        document = opened
                    }
                    state.update {
                        it.copy(documentName = imported.name, pageCount = opened.pageCount, previewPage = 0, preview = null, range = "")
                    }
                    null
                } catch (e: Exception) {
                    "Cannot open this file: ${e.message}"
                }
            }
            if (error != null) state.update { it.copy(message = error) } else drawPreview()
        }
    }

    private fun drawPreview() {
        previewJob?.cancel()
        previewJob = viewModelScope.launch(Dispatchers.IO) {
            documentLock.withLock {
                val document = document ?: return@withLock
                val s = state.value
                val bitmap = runCatching { Layout.preview(document, s.previewPage, s.options.paper, s.fit, 720) }
                state.update { it.copy(preview = bitmap.getOrNull(), message = bitmap.exceptionOrNull()?.message ?: it.message) }
            }
        }
    }

    fun print() {
        val s = state.value
        val files = files ?: return
        submit(s.options.copy(jobName = files.name), s.pages) { files.open() }
    }

    fun printTestPage() {
        val s = state.value
        val printer = s.printer
        val options = s.options.copy(jobName = "potg test page", copies = 1)
        val lines = listOf(
            printer?.name ?: "File",
            "Driver: ${printer?.driver?.label ?: Driver.HBP.label}",
            "Paper: ${options.paper.label}, ${options.dpi} dpi, ${options.halftone.name.lowercase()} halftone",
        )
        submit(options, null) { TestPage(options.paper, lines) }
    }

    private fun submit(options: PrintOptions, pages: List<Int>?, document: () -> Document) {
        val s = state.value
        val key = s.selected ?: return
        val printer = s.printer
        viewModelScope.launch {
            // The foreground service may only start once we have access to the printer.
            val device = (printer?.link as? Link.Usb)?.device
            if (device != null && !withContext(Dispatchers.IO) { UsbPrinters.ensurePermission(app, device) }) {
                state.update { it.copy(message = "No permission to use the printer") }
                return@launch
            }
            PrintJobs.submit(app, key, options, s.fit, pages, document = document)
            if (printer != null) PrintJobService.start(app)
        }
    }
}

class MainActivity : ComponentActivity() {
    private val model: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) handle(intent)
        setContent { PotgTheme { Screen(model) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    override fun onStart() {
        super.onStart()
        model.refreshPrinters()
        model.startDiscovery()
    }

    override fun onStop() {
        super.onStop()
        model.stopDiscovery()
    }

    private fun handle(intent: Intent) {
        val uris = when (intent.action) {
            Intent.ACTION_VIEW -> listOfNotNull(intent.data)
            // The shared files are in the clip data for both kinds of SEND.
            Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE ->
                intent.clipData?.let { clip -> (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri } }.orEmpty()
            else -> emptyList()
        }
        // Only content from other apps; a file: URI could point at our own private files.
        model.open(uris.filter { it.scheme == "content" })
    }
}

@Composable
private fun PotgTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val context = LocalContext.current
    val colors = when {
        Build.VERSION.SDK_INT >= 31 -> if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> darkColorScheme()
        else -> lightColorScheme()
    }
    MaterialTheme(colorScheme = colors, content = content)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Screen(model: MainViewModel) {
    val state by model.state.collectAsStateWithLifecycle()
    val job by PrintJobs.state.collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { model.open(it) }
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val busy = job != null && job?.result == null

    fun start(action: () -> Unit) {
        // Printing works without it; only the progress notification needs this.
        if (Build.VERSION.SDK_INT >= 33) askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        action()
    }

    Scaffold(
        topBar = { TopAppBar(title = { Text("potg") }) },
        bottomBar = {
            Surface(tonalElevation = 3.dp) {
                Column(
                    Modifier.fillMaxWidth().padding(16.dp).padding(bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    job?.let { JobRow(it) }
                    Button(
                        onClick = { start(model::print) },
                        enabled = !busy && state.selected != null && state.pageCount > 0 && !state.pages.isNullOrEmpty(),
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Print") }
                }
            }
        },
    ) { padding ->
        Column(
            Modifier.padding(padding).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            state.message?.let { message ->
                Surface(color = MaterialTheme.colorScheme.errorContainer, shape = MaterialTheme.shapes.medium) {
                    Row(Modifier.fillMaxWidth().padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(message, Modifier.weight(1f).padding(vertical = 12.dp))
                        TextButton(onClick = model::clearMessage) { Text("Dismiss") }
                    }
                }
            }
            PrinterSection(state, model, onTestPage = { start(model::printTestPage) }, busy)
            DocumentSection(state, model, onOpen = { picker.launch(arrayOf("application/pdf", "image/*")) })
            OptionsSection(state, model)
            Spacer(Modifier)
        }
    }
}

@Composable
private fun JobRow(job: JobState) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(job.name, style = MaterialTheme.typography.labelLarge, maxLines = 1)
            Text(
                job.describe(),
                style = MaterialTheme.typography.bodyMedium,
                color = if (job.result == JobState.Result.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (job.result == null) {
            TextButton(onClick = { PrintJobs.cancel(job.id) }) { Text("Cancel") }
        } else {
            TextButton(onClick = PrintJobs::dismiss) { Text("Dismiss") }
        }
    }
    if (job.result == null) {
        if (job.pages > 0) {
            LinearProgressIndicator(progress = { job.page.toFloat() / job.pages }, modifier = Modifier.fillMaxWidth())
        } else {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Text(title, style = MaterialTheme.typography.titleMedium)
    content()
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PrinterSection(state: UiState, model: MainViewModel, onTestPage: () -> Unit, busy: Boolean) = Section("Printer") {
    var adding by rememberSaveable { mutableStateOf(false) }
    if (state.printers.isEmpty()) {
        Text("Connect a printer with a USB cable (phones usually need a USB-C to USB-A adapter), or add one from your network.")
    }
    if (state.printers.size > 1 || BuildConfig.DEBUG) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            state.printers.forEach { p ->
                FilterChip(selected = p.key == state.selected, onClick = { model.select(p.key) }, label = { Text(p.name) })
            }
            if (BuildConfig.DEBUG) {
                FilterChip(
                    selected = state.selected == FILE_PRINTER,
                    onClick = { model.select(FILE_PRINTER) },
                    label = { Text("File (debug)") },
                )
            }
        }
    }
    state.printer?.let { PrinterDetails(it, state, model) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (state.selected != null) OutlinedButton(onClick = onTestPage, enabled = !busy) { Text("Print test page") }
        OutlinedButton(onClick = { adding = true }) { Text("Add network printer") }
    }
    if (adding) {
        AddPrinterDialog(
            state,
            onNearby = { model.addNearby(it); adding = false },
            onAddress = { model.addAddress(it); adding = false },
            onDismiss = { adding = false },
        )
    }
    if (state.contacting) {
        Text("Contacting the printer", color = MaterialTheme.colorScheme.onSurfaceVariant)
        LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}

@Composable
private fun PrinterDetails(printer: Printer, state: UiState, model: MainViewModel) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    var choosingModel by rememberSaveable { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(printer.name, style = MaterialTheme.typography.bodyLarge)
            Text(printer.where, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        }
        if (printer.link is Link.Network) TextButton(onClick = { model.forget(printer) }) { Text("Forget") }
    }
    if (!printer.permitted) {
        Text("Android asks before an app may use a USB device.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        Button(onClick = { model.identify(printer) }) { Text("Allow access") }
        return@Column
    }
    val automatic = "Automatic: ${printer.candidates.firstOrNull()?.label ?: "none found"}"
    // null stands for automatic, and Unit for choosing a model
    val choices = listOf<Any?>(null) + printer.candidates.drop(1) + (printer.simpleDrivers - printer.candidates.toSet()) + Unit
    Choice("Driver", printer.chosen?.label ?: automatic, choices, {
        when (it) {
            null -> automatic
            is DriverChoice -> it.label
            else -> "Choose a model…"
        }
    }) {
        if (it is Unit) choosingModel = true else model.setDriver(printer, it as DriverChoice?)
    }
    if (printer.driver == null) {
        Text(
            "This printer did not name a language that potg speaks. You can choose its model or a driver by hand, " +
                "but the wrong one may print pages of garbage.",
            color = MaterialTheme.colorScheme.error,
        )
    }
    if (printer.driver?.model?.needsFirmware == true) {
        Text(
            "This printer loses its firmware when it is switched off, and potg cannot send it. " +
                "It only prints after a computer with HP's driver has set it up.",
            color = MaterialTheme.colorScheme.error,
        )
    }
    if (choosingModel) {
        ModelDialog(
            state.models,
            onChoose = { model.setDriver(printer, DriverChoice(it.driver, it)); choosingModel = false },
            onDismiss = { choosingModel = false },
        )
    }
}

@Composable
private fun AddPrinterDialog(state: UiState, onNearby: (NetworkPrinter) -> Unit, onAddress: (String) -> Unit, onDismiss: () -> Unit) {
    var address by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add network printer") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (state.nearby.isEmpty()) {
                    Text("Searching the network. Printers that are found appear here.")
                }
                state.nearby.forEach { printer ->
                    Column(Modifier.fillMaxWidth().clickable(role = Role.Button) { onNearby(printer) }.padding(vertical = 12.dp)) {
                        Text(printer.name)
                        Text(
                            printer.endpoints.first().host,
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                OutlinedTextField(
                    value = address,
                    onValueChange = { address = it },
                    label = { Text("Or enter an address") },
                    placeholder = { Text("192.168.1.20") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                )
            }
        },
        confirmButton = { TextButton(onClick = { onAddress(address) }, enabled = address.isNotBlank()) { Text("Add") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun ModelDialog(models: List<PrinterModel>, onChoose: (PrinterModel) -> Unit, onDismiss: () -> Unit) {
    var search by rememberSaveable { mutableStateOf("") }
    val matches = remember(search, models) {
        val words = search.trim().split(' ').filter { it.isNotEmpty() }
        models.filter { model -> words.all { model.name.contains(it, ignoreCase = true) } }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Choose a model") },
        text = {
            Column {
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it },
                    label = { Text("Search ${models.size} models") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    items(matches, key = { "${it.driver}/${it.id}" }) { model ->
                        Column(Modifier.fillMaxWidth().clickable(role = Role.Button) { onChoose(model) }.padding(vertical = 10.dp)) {
                            Text(model.name)
                            Text(
                                model.driver.label,
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun DocumentSection(state: UiState, model: MainViewModel, onOpen: () -> Unit) = Section("Document") {
    if (state.documentName == null) {
        Text("Open PDFs or images here, or share them to potg from another app.")
    } else {
        Text(state.documentName, maxLines = 2)
    }
    OutlinedButton(onClick = onOpen) { Text(if (state.documentName == null) "Open" else "Open another") }
    if (state.pageCount > 0) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            val paper = state.options.paper
            val frame = Modifier.widthIn(max = 260.dp).fillMaxWidth()
                .aspectRatio((paper.widthPt / paper.heightPt).toFloat())
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant)
            val preview = state.preview
            if (preview != null) {
                Image(preview.asImageBitmap(), "Preview of page ${state.previewPage + 1}", frame)
            } else {
                Spacer(frame.background(Color.White))
            }
            if (state.pageCount > 1) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { model.showPage(state.previewPage - 1) }, enabled = state.previewPage > 0) { Text("Previous") }
                    Text("${state.previewPage + 1} / ${state.pageCount}")
                    TextButton(
                        onClick = { model.showPage(state.previewPage + 1) },
                        enabled = state.previewPage < state.pageCount - 1,
                    ) { Text("Next") }
                }
            }
        }
    }
}

@Composable
private fun OptionsSection(state: UiState, model: MainViewModel) = Section("Options") {
    val o = state.options
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Copies", Modifier.weight(1f))
        TextButton(onClick = { model.setOptions(o.copy(copies = o.copies - 1)) }, enabled = o.copies > 1) { Text("−") }
        Text("${o.copies}")
        TextButton(onClick = { model.setOptions(o.copy(copies = o.copies + 1)) }, enabled = o.copies < 99) { Text("+") }
    }
    if (state.pageCount > 1) {
        OutlinedTextField(
            value = state.range,
            onValueChange = model::setRange,
            label = { Text("Pages") },
            placeholder = { Text("All, or e.g. 1-3, 5") },
            isError = state.pages == null,
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
    }
    Choice("Paper", o.paper.label, Paper.entries, { it.label }) { model.setOptions(o.copy(paper = it)) }
    if (state.trays.size > 1) Choice("Tray", o.tray.label, state.trays, { it.label }) { model.setOptions(o.copy(tray = it)) }
    if (state.mediaTypes.size > 1) {
        Choice("Paper type", o.mediaType.label, state.mediaTypes, { it.label }) { model.setOptions(o.copy(mediaType = it)) }
    }
    Choice("Two-sided", o.duplex.label, Duplex.entries, { it.label }) { model.setOptions(o.copy(duplex = it)) }
    Choice("Quality", "${o.dpi} dpi", listOf(300, 600), { "$it dpi" }) { model.setOptions(o.copy(dpi = it)) }
    Toggle("Fit to paper", state.fit, model::setFit)
    val driver = state.printer?.driver?.driver
    if (driver in listOf(Driver.IPP, Driver.URF, Driver.GUTENPRINT, Driver.POSTSCRIPT)) {
        Toggle("Colour, if the printer has it", o.color) { model.setOptions(o.copy(color = it)) }
    }
    if (driver in listOf(null, Driver.HBP, Driver.PCL5, Driver.GUTENPRINT)) {
        Toggle("Save toner or ink", o.tonerSave) { model.setOptions(o.copy(tonerSave = it)) }
    }
    if (driver in listOf(null, Driver.HBP, Driver.PCL5, Driver.FOO2ZJS)) {
        Choice("Greys", o.halftone.label, Halftone.entries, { it.label }) { model.setOptions(o.copy(halftone = it)) }
    }
}

private val Duplex.label
    get() = when (this) {
        Duplex.NONE -> "Off"
        Duplex.LONG_EDGE -> "Flip on long edge"
        Duplex.SHORT_EDGE -> "Flip on short edge"
    }

private val Halftone.label
    get() = when (this) {
        Halftone.DIFFUSION -> "Fine detail"
        Halftone.DOTS -> "Smooth dots"
    }

@Composable
private fun Toggle(label: String, checked: Boolean, onChange: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(checked, role = Role.Switch, onValueChange = onChange),
    verticalAlignment = Alignment.CenterVertically,
) {
    Text(label, Modifier.weight(1f))
    Switch(checked = checked, onCheckedChange = null)
}

@Composable
private fun <T> Choice(label: String, value: String, choices: List<T>, name: (T) -> String, onChoose: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Column {
            TextButton(onClick = { open = true }) { Text(value) }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                choices.forEach { choice ->
                    DropdownMenuItem(text = { Text(name(choice)) }, onClick = {
                        open = false
                        onChoose(choice)
                    })
                }
            }
        }
    }
}
