// SPDX-License-Identifier: GPL-3.0-or-later
package zone.ave.potg

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import zone.ave.potg.core.Driver
import zone.ave.potg.core.Duplex
import zone.ave.potg.core.Halftone
import zone.ave.potg.core.MediaType
import zone.ave.potg.core.Paper
import zone.ave.potg.core.Tray

@Composable
fun PrintScreen(
    state: UiState,
    model: MainViewModel,
    onOpen: () -> Unit,
    onPrinters: () -> Unit,
    onSettings: () -> Unit,
    onSetUp: (String) -> Unit,
    onPrint: () -> Unit,
) {
    var settings by rememberSaveable { mutableStateOf(false) }
    val hasDocument = state.pageCount > 0
    val document = @Composable { modifier: Modifier ->
        if (hasDocument) DocumentPreview(state, model, onOpen, modifier) else NoDocument(onOpen, modifier)
    }
    val controls = @Composable { modifier: Modifier ->
        Column(modifier.navigationBarsPadding().padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 20.dp), Arrangement.spacedBy(10.dp)) {
            if (hasDocument) {
                Copies(state.options.copies) { model.setOptions(state.options.copy(copies = it)) }
                SettingsSummary(state) { settings = true }
            }
            PrintButton(state, onOpen, onPrinters, onSetUp, onPrint)
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        if (maxWidth > maxHeight) {
            Row {
                document(Modifier.weight(1f).fillMaxHeight())
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                    TopRow(state, onPrinters, onSettings)
                    controls(Modifier)
                }
            }
        } else {
            Column {
                TopRow(state, onPrinters, onSettings)
                document(Modifier.weight(1f).fillMaxWidth())
                if (hasDocument) {
                    Surface(
                        Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surface,
                        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
                    ) { controls(Modifier) }
                } else {
                    controls(Modifier)
                }
            }
        }
    }
    if (settings) SettingsSheet(state, model) { settings = false }
}

@Composable
private fun TopRow(state: UiState, onPrinters: () -> Unit, onSettings: () -> Unit) = Row(
    Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically,
) {
    PrinterCard(state, Modifier.weight(1f), onPrinters)
    IconButton(onSettings, Modifier.padding(start = 4.dp)) { Icon(Icons.Settings, "Settings") }
}

@Composable
private fun PrinterCard(state: UiState, modifier: Modifier, onClick: () -> Unit) = Surface(
    onClick, modifier,
    color = MaterialTheme.colorScheme.surface, shape = RoundedCornerShape(18.dp),
) {
    val printer = state.printer
    Row(Modifier.heightIn(min = 64.dp).padding(start = 16.dp, end = 12.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Printer, null)
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            val file = state.selected == FILE_PRINTER
            Text(
                printer?.name ?: if (file) "File (debug)" else "No printer",
                style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (!file) Muted(printer?.where ?: "Connect by USB or network")
        }
        Icon(Icons.Next, null, Modifier.size(20.dp))
    }
}

/** Does the next thing that is missing before printing is possible. */
@Composable
private fun PrintButton(state: UiState, onOpen: () -> Unit, onPrinters: () -> Unit, onSetUp: (String) -> Unit, onPrint: () -> Unit) {
    val printer = state.printer
    when {
        state.pageCount == 0 -> BigButton("Open files", onClick = onOpen)
        state.selected == null -> BigButton("Choose a printer", onClick = onPrinters)
        // A printer that has not been identified yet may still get a driver when the job starts.
        printer != null && printer.permitted && printer.driver == null -> BigButton("Set up printer") { onSetUp(printer.key) }
        else -> {
            val pages = state.pages.orEmpty().size
            val perCopy = if (state.options.duplex == Duplex.NONE) pages else (pages + 1) / 2
            val sheets = perCopy * state.options.copies
            val label = if (sheets == 0) "Print" else if (sheets == 1) "Print on 1 sheet" else "Print on $sheets sheets"
            BigButton(label, enabled = sheets > 0, onClick = onPrint)
        }
    }
}

@Composable
private fun NoDocument(onOpen: () -> Unit, modifier: Modifier) = Column(
    modifier.verticalScroll(rememberScrollState()).padding(horizontal = 28.dp, vertical = 16.dp),
    Arrangement.spacedBy(26.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
) {
    val outline = MaterialTheme.colorScheme.outline
    Box(
        Modifier.widthIn(max = 190.dp).fillMaxWidth().aspectRatio(210 / 297f)
            .drawBehind {
                val dash = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx()))
                drawRoundRect(outline, cornerRadius = CornerRadius(4.dp.toPx()), style = Stroke(2.dp.toPx(), pathEffect = dash))
            }
            .clickable(role = Role.Button, onClickLabel = "Open files", onClick = onOpen),
        Alignment.Center,
    ) { Icon(Icons.Plus, "Open files", Modifier.size(44.dp), tint = MaterialTheme.colorScheme.primary) }
    Column(Modifier, Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally) {
        Text(
            "What do you want to print?", Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center,
        )
        Text(
            "Open a PDF or pictures here, or share them to PrintOnTheGo from another app.",
            color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
        )
    }
}

/** A sheet of paper, which stays white in the dark theme. */
@Composable
fun Sheet(preview: Bitmap?, description: String?, modifier: Modifier) = Box(modifier.shadow(6.dp).background(Color.White)) {
    if (preview != null) Image(preview.asImageBitmap(), description, Modifier.fillMaxSize())
}

@Composable
private fun DocumentPreview(state: UiState, model: MainViewModel, onOpen: () -> Unit, modifier: Modifier) = Column(
    modifier.padding(horizontal = 12.dp), horizontalAlignment = Alignment.CenterHorizontally,
) {
    val paper = state.options.paper
    val ratio = (paper.widthPt / paper.heightPt).toFloat()
    Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 48.dp, vertical = 14.dp), Alignment.Center) {
        if (state.previewPage < state.pageCount - 1) {
            Box(Modifier.offset(10.dp, 8.dp).aspectRatio(ratio).shadow(2.dp).background(Color.White))
        }
        Sheet(
            state.preview, "Preview of page ${state.previewPage + 1}",
            Modifier.aspectRatio(ratio).pointerInput(state.previewPage) {
                var moved = 0f
                detectHorizontalDragGestures(onDragStart = { moved = 0f }, onDragEnd = {
                    if (moved < -40.dp.toPx()) model.showPage(state.previewPage + 1)
                    if (moved > 40.dp.toPx()) model.showPage(state.previewPage - 1)
                }) { _, by -> moved += by }
            },
        )
    }
    Row(Modifier.padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        if (state.pageCount > 1) {
            IconButton({ model.showPage(state.previewPage - 1) }, enabled = state.previewPage > 0) {
                Icon(Icons.Back, "Previous page", Modifier.size(20.dp))
            }
        }
        Column(Modifier.weight(1f, fill = false).padding(horizontal = 4.dp)) {
            Text(state.documentName.orEmpty(), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
            Muted("Page ${state.previewPage + 1} of ${state.pageCount}")
        }
        if (state.pageCount > 1) {
            IconButton({ model.showPage(state.previewPage + 1) }, enabled = state.previewPage < state.pageCount - 1) {
                Icon(Icons.Next, "Next page", Modifier.size(20.dp))
            }
        }
        TextButton(onOpen) { Text("Change") }
    }
}

@Composable
private fun Copies(copies: Int, onChange: (Int) -> Unit) = Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    Text("Copies", Modifier.weight(1f))
    val shape = RoundedCornerShape(14.dp)
    FilledTonalIconButton({ onChange(copies - 1) }, Modifier.size(48.dp), copies > 1, shape) { Icon(Icons.Minus, "Fewer copies") }
    Text("$copies", Modifier.widthIn(min = 48.dp), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
    FilledTonalIconButton({ onChange(copies + 1) }, Modifier.size(48.dp), copies < 99, shape) { Icon(Icons.Plus, "More copies") }
}

@Composable
private fun SettingsSummary(state: UiState, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Print settings", onClick = onClick).heightIn(min = 60.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    val o = state.options
    Column(Modifier.weight(1f)) {
        val pages = if (state.range.isBlank()) null else "Pages ${state.range}"
        val sides = if (o.duplex == Duplex.NONE) "one-sided" else "two-sided"
        Text(listOfNotNull(pages, o.paper.label, sides, "${o.dpi} dpi").joinToString(", "))
        val tray = if (o.tray == Tray.AUTO) "Automatic tray" else o.tray.label
        val type = if (o.mediaType == MediaType.PLAIN) "plain paper" else o.mediaType.label.lowercase()
        val saving = "saving toner or ink".takeIf { o.tonerSave && state.driver in SAVES_TONER }
        Muted(listOfNotNull(tray, type, saving).joinToString(", "))
    }
    Icon(Icons.Next, null, Modifier.size(20.dp))
}

private val UiState.driver get() = printer?.driver?.driver
private val HAS_COLOR = listOf(Driver.IPP, Driver.URF, Driver.GUTENPRINT, Driver.POSTSCRIPT)
private val SAVES_TONER = listOf(null, Driver.HBP, Driver.PCL5, Driver.GUTENPRINT)
private val HAS_HALFTONES = listOf(null, Driver.HBP, Driver.PCL5, Driver.FOO2ZJS)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsSheet(state: UiState, model: MainViewModel, onClosed: () -> Unit) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val o = state.options
    ModalBottomSheet(onClosed, sheetState = sheet) {
        Column(Modifier.padding(horizontal = 20.dp)) {
            Text("Print settings", Modifier.padding(bottom = 8.dp).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                if (state.pageCount > 1) {
                    PageRange(state, model)
                    Line()
                }
                Choice("Two-sided", o.duplex.label, Duplex.entries, { it.label }) { model.setOptions(o.copy(duplex = it)) }
                Line()
                Choice("Paper", o.paper.label, Paper.entries, { it.label }) { model.setOptions(o.copy(paper = it)) }
                Line()
                if (state.trays.size > 1) {
                    Choice("Tray", o.tray.label, state.trays, { it.label }) { model.setOptions(o.copy(tray = it)) }
                    Line()
                }
                if (state.mediaTypes.size > 1) {
                    Choice("Paper type", o.mediaType.label, state.mediaTypes, { it.label }) { model.setOptions(o.copy(mediaType = it)) }
                    Line()
                }
                Choice("Quality", "${o.dpi} dpi", listOf(600, 300), { "$it dpi" }) { model.setOptions(o.copy(dpi = it)) }
                Line()
                if (state.driver in HAS_HALFTONES) {
                    Choice("Grays", o.halftone.label, Halftone.entries, { it.label }) { model.setOptions(o.copy(halftone = it)) }
                    Line()
                }
                Toggle("Fit to paper", state.fit, onChange = model::setFit)
                if (state.driver in HAS_COLOR) {
                    Line()
                    Toggle("Color, if the printer has it", o.color) { model.setOptions(o.copy(color = it)) }
                }
                if (state.driver in SAVES_TONER) {
                    Line()
                    Toggle("Save toner or ink", o.tonerSave) { model.setOptions(o.copy(tonerSave = it)) }
                }
            }
            Box(Modifier.padding(top = 14.dp, bottom = 20.dp)) {
                BigButton("Done") { scope.launch { sheet.hide() }.invokeOnCompletion { onClosed() } }
            }
        }
    }
}

@Composable
private fun PageRange(state: UiState, model: MainViewModel) = Column {
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Pages", Modifier.padding(end = 16.dp))
        val style = MaterialTheme.typography.labelLarge.copy(textAlign = TextAlign.End, color = MaterialTheme.colorScheme.primary)
        BasicTextField(
            state.range, model::setRange, Modifier.weight(1f).semantics { contentDescription = "Pages to print" },
            textStyle = style, singleLine = true, cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
        ) { field ->
            Box(Modifier.padding(vertical = 14.dp), Alignment.CenterEnd) {
                if (state.range.isEmpty()) Text("All ${state.pageCount}, or type 1-2, 5", style = style.copy(color = MaterialTheme.colorScheme.onSurfaceVariant))
                field()
            }
        }
    }
    if (state.pages == null) {
        Text(
            "Write pages from 1 to ${state.pageCount}, such as 1-2, ${state.pageCount}.", Modifier.padding(bottom = 10.dp),
            color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium,
        )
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
