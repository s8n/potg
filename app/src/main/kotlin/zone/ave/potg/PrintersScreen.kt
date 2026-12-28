// SPDX-License-Identifier: GPL-3.0-or-later
package zone.ave.potg

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import zone.ave.potg.core.DriverChoice
import zone.ave.potg.core.Halftoner
import zone.ave.potg.core.PrinterModel

@Composable
fun PrintersScreen(
    state: UiState,
    model: MainViewModel,
    onBack: () -> Unit,
    onSelected: () -> Unit,
    onSetUp: (String) -> Unit,
    onTestFile: () -> Unit,
) = Column(Modifier.fillMaxSize()) {
    ScreenTitle("Printers", onBack)
    Column(
        Modifier.imePadding().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
        Arrangement.spacedBy(24.dp),
    ) {
        if (state.printers.isNotEmpty() || BuildConfig.DEBUG) {
            Group("Your printers") {
                state.printers.forEach { printer ->
                    val detail = when {
                        !printer.permitted -> "${printer.where}, needs permission"
                        printer.driver == null -> "${printer.where}, not set up"
                        else -> printer.where
                    }
                    PrinterRow(printer.name, detail, printer.key == state.selected, onClick = {
                        model.select(printer.key)
                        if (printer.permitted && printer.driver == null) onSetUp(printer.key) else onSelected()
                    }) {
                        IconButton({ onSetUp(printer.key) }) { Icon(Icons.Adjust, "Set up ${printer.name}") }
                    }
                }
                if (BuildConfig.DEBUG) {
                    PrinterRow("File (debug)", "Writes files/output.prn", state.selected == FILE_PRINTER, onClick = {
                        model.select(FILE_PRINTER)
                        onSelected()
                    }) { SecondButton("Test page", onClick = onTestFile) }
                }
            }
        }
        if (state.nearby.isNotEmpty()) {
            Group("Found on your network") {
                state.nearby.forEach { printer ->
                    PrinterRow(printer.name, printer.endpoints.first().host, false) { SecondButton("Add") { model.addNearby(printer) } }
                }
            }
        } else {
            Muted("Searching your network. Printers that are found appear here.", Modifier.padding(horizontal = 16.dp))
        }
        AddByAddress(state.contacting, model::addAddress)
        Muted(
            "USB printers appear here when you plug them in. Phones usually need a USB-C to USB-A adapter.",
            Modifier.padding(horizontal = 16.dp),
        )
    }
}

@Composable
private fun PrinterRow(name: String, detail: String, selected: Boolean, onClick: (() -> Unit)? = null, action: @Composable () -> Unit) = Row(
    Modifier.fillMaxWidth()
        .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClickLabel = "Use this printer", onClick = onClick) else Modifier)
        .heightIn(min = 68.dp).padding(start = 16.dp, end = 10.dp, top = 8.dp, bottom = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    if (selected) Icon(Icons.Check, "Selected", tint = MaterialTheme.colorScheme.primary) else Icon(Icons.Printer, null)
    Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
        Text(name, style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Muted(detail)
    }
    action()
}

@Composable
private fun AddByAddress(contacting: Boolean, onAdd: (String) -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    var address by rememberSaveable { mutableStateOf("") }
    val focus = LocalFocusManager.current
    val add = {
        focus.clearFocus()
        onAdd(address)
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedTextField(
            address, { address = it }, Modifier.weight(1f),
            label = { Text("Add by address") }, placeholder = { Text("192.168.1.50") }, singleLine = true, shape = RoundedCornerShape(14.dp),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
            keyboardActions = KeyboardActions(onGo = { if (address.isNotBlank() && !contacting) add() }),
        )
        SecondButton("Add", Modifier.padding(top = 8.dp), address.isNotBlank() && !contacting, add)
    }
    if (contacting) {
        Muted("Contacting the printer")
        LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}

@Composable
fun PrinterScreen(printer: Printer, model: MainViewModel, onBack: () -> Unit, onChooseModel: () -> Unit, onTestPage: () -> Unit) = Column(Modifier.fillMaxSize()) {
    ScreenTitle(printer.name, onBack)
    Column(
        Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 24.dp),
        Arrangement.spacedBy(20.dp),
    ) {
        val unknown = printer.permitted && printer.driver == null
        when {
            !printer.permitted -> Question("May PrintOnTheGo use this printer?", "Android asks before an app may use a USB device. PrintOnTheGo then asks the printer what it is.")
            unknown -> Question("Which printer is this?", "It did not say which printer languages it understands. Choose its model and PrintOnTheGo will use the right driver.")
            else -> Muted(printer.where)
        }
        if (!printer.permitted) {
            BigButton("Allow access") { model.identify(printer) }
            return@Column
        }
        if (unknown) BigButton("Choose a model", onClick = onChooseModel)
        Card {
            val inset = Modifier.padding(horizontal = 18.dp)
            if (unknown) {
                Text("Not in the list?", inset.padding(top = 16.dp), style = MaterialTheme.typography.titleMedium)
                Muted(
                    "Try a general driver, and print the test page first. The wrong driver can print pages of garbage.",
                    inset.padding(top = 4.dp, bottom = 8.dp),
                )
                Line()
            }
            val best = printer.candidates.firstOrNull()
            val automatic = if (best == null) "None" else "Automatic: ${best.label}"
            // null stands for automatic.
            val choices = listOf<DriverChoice?>(null) + printer.candidates.drop(1) + (printer.simpleDrivers - printer.candidates.toSet())
            Choice("Driver", printer.chosen?.label ?: automatic, choices, { it?.label ?: automatic }, inset) { model.setDriver(printer, it) }
            if (!unknown) {
                Line()
                Row(
                    Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onChooseModel).then(inset).heightIn(min = 52.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Choose a model instead", Modifier.weight(1f))
                    Icon(Icons.Next, null)
                }
                if (printer.makesDots) {
                    Line()
                    Lightness(printer, model, inset)
                }
            }
        }
        if (printer.driver?.model?.needsFirmware == true) {
            Text(
                "This printer loses its firmware when it is switched off, and PrintOnTheGo cannot send it. " +
                    "It only prints after a computer with HP's driver has set it up.",
                color = MaterialTheme.colorScheme.error,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SecondButton("Print test page", Modifier.weight(1f), !unknown, onTestPage)
            if (printer.link is Link.Network) {
                SecondButton("Forget") {
                    model.forget(printer)
                    onBack()
                }
            }
        }
    }
}

/** Makes grays lighter or darker on one printer. Text and other solid black stay as they are. */
@Composable
fun Lightness(printer: Printer, model: MainViewModel, modifier: Modifier = Modifier) = Column(modifier.fillMaxWidth().padding(vertical = 12.dp)) {
    var value by remember(printer.key, printer.lightness) { mutableFloatStateOf(printer.lightness.toFloat()) }
    val label = lightnessLabel(value.roundToInt())
    Row {
        Text("Gray level", Modifier.weight(1f))
        Muted(label)
    }
    Slider(
        value, { value = it }, Modifier.semantics {
            contentDescription = "Gray level"
            stateDescription = label
        },
        valueRange = -Halftoner.MAX_LIGHTNESS.toFloat()..Halftoner.MAX_LIGHTNESS.toFloat(), steps = 2 * Halftoner.MAX_LIGHTNESS - 1,
        onValueChangeFinished = { model.setLightness(printer, value.roundToInt()) },
    )
    Muted("If photos and grays come out too dark, move this to the right. It is saved for this printer.")
}

fun lightnessLabel(value: Int) = when {
    value > 0 -> "Lighter by $value"
    value < 0 -> "Darker by ${-value}"
    else -> "Normal"
}

@Composable
private fun Question(title: String, text: String) = Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
    Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium)
    Text(text)
}

@Composable
fun ModelScreen(models: List<PrinterModel>, onBack: () -> Unit, onChoose: (DriverChoice) -> Unit) = Column(Modifier.fillMaxSize().imePadding()) {
    var search by rememberSaveable { mutableStateOf("") }
    val matches = remember(search, models) {
        val words = search.trim().split(' ').filter { it.isNotEmpty() }
        models.filter { model -> words.all { model.name.contains(it, ignoreCase = true) } }
    }
    ScreenTitle("Choose a model", onBack)
    OutlinedTextField(
        search, { search = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        placeholder = { Text("Search ${"%,d".format(models.size)} models") }, singleLine = true, shape = RoundedCornerShape(16.dp),
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
    )
    Surface(
        Modifier.fillMaxSize().padding(start = 16.dp, end = 16.dp, top = 16.dp),
        color = MaterialTheme.colorScheme.surface, shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
    ) {
        if (matches.isEmpty()) Text("No model matches. Try just the number, such as 1022.", Modifier.padding(18.dp))
        LazyColumn(contentPadding = WindowInsets.navigationBars.asPaddingValues()) {
            items(matches, key = { "${it.driver}/${it.id}" }) { model ->
                Column(
                    Modifier.fillMaxWidth().clickable(role = Role.Button) { onChoose(DriverChoice(model.driver, model)) }
                        .heightIn(min = 64.dp).padding(horizontal = 18.dp, vertical = 10.dp),
                    Arrangement.Center,
                ) {
                    Text(model.name, style = MaterialTheme.typography.labelLarge)
                    Muted(model.driver.label + if (model.needsFirmware) ". Needs a computer to load its firmware" else "")
                }
                Line()
            }
        }
    }
}
