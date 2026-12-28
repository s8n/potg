// SPDX-License-Identifier: GPL-3.0-or-later
package zone.ave.potg

import android.Manifest
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle

private enum class Place(val back: Place?) { PRINT(null), PRINTERS(PRINT), PRINTER(PRINTERS), MODEL(PRINTER), SETTINGS(PRINT), LICENSES(SETTINGS), LICENSE(LICENSES) }

@Composable
fun App(model: MainViewModel) {
    val state by model.state.collectAsStateWithLifecycle()
    val job by PrintJobs.state.collectAsStateWithLifecycle()
    val missed by PrintJobs.missed.collectAsStateWithLifecycle()
    var place by rememberSaveable { mutableStateOf(Place.PRINT) }
    /** The printer that [Place.PRINTER] and [Place.MODEL] are about. */
    var about by rememberSaveable { mutableStateOf<String?>(null) }
    /** The entry that [Place.LICENSE] shows. */
    var license by rememberSaveable { mutableStateOf(0) }
    var panel by rememberSaveable { mutableStateOf<Panel?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { model.open(it) }
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}

    fun start(action: () -> Unit) {
        // Printing works without it; only the progress notification needs this.
        if (Build.VERSION.SDK_INT >= 33) askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        action()
    }

    fun setUp(key: String) {
        about = key
        place = Place.PRINTER
    }

    LaunchedEffect(state.added) {
        val printer = state.printers.firstOrNull { it.key == state.added } ?: return@LaunchedEffect
        // Contacting a printer takes a while, so another screen may be open by now.
        if (place == Place.PRINTERS) {
            if (printer.driver == null) setUp(printer.key) else place = Place.PRINT
        }
        model.clearAdded()
    }

    LaunchedEffect(state.printers) {
        // The models are there once the printers have been listed for the first time.
        val gone = state.models.isNotEmpty() && state.printers.none { it.key == about }
        if (gone && (place == Place.PRINTER || place == Place.MODEL)) place = Place.PRINTERS
    }

    // Files can also come from other apps, whatever screen this one was left on.
    LaunchedEffect(state.opening) {
        if (!state.opening) return@LaunchedEffect
        place = Place.PRINT
        panel = null
        job?.let { PrintJobs.dismiss(it.id) }
        model.clearOpening()
    }

    PotgTheme(state.wallpaperColors) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            // Jobs from Android's print dialog are shown while they run, but their results belong in that dialog.
            val shown = job?.takeIf { it.result == null } ?: missed.firstOrNull()
                ?: job?.takeIf { it.own != null && it.result != JobState.Result.CANCELLED }
            if (shown != null) {
                BackHandler(shown.result != null) { PrintJobs.dismiss(shown.id) }
                JobScreen(shown)
                return@Surface
            }
            BackHandler(place != Place.PRINT) { place = place.back!! }
            Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))) {
                state.message?.let { MessageBar(it, model::clearMessage) }
                val printer = state.printers.firstOrNull { it.key == about }
                when {
                    place == Place.PRINT -> PrintScreen(
                        state, model, panel,
                        onPanel = { panel = it },
                        onOpen = { picker.launch(arrayOf("application/pdf", "image/*")) },
                        onPrinters = { place = Place.PRINTERS },
                        onSettings = { place = Place.SETTINGS },
                        onSetUp = ::setUp,
                        onPrint = { start(model::print) },
                    )
                    place == Place.SETTINGS -> SettingsScreen(state, model, onBack = { place = Place.PRINT }) { place = Place.LICENSES }
                    place == Place.LICENSES -> LicensesScreen(onBack = { place = Place.SETTINGS }) {
                        license = it
                        place = Place.LICENSE
                    }
                    place == Place.LICENSE -> LicenseScreen(license) { place = Place.LICENSES }
                    place == Place.MODEL && printer != null -> ModelScreen(state.models, onBack = { place = Place.PRINTER }) {
                        model.setDriver(printer, it)
                        place = Place.PRINTER
                    }
                    place == Place.PRINTER && printer != null -> PrinterScreen(
                        printer, model,
                        onBack = { place = Place.PRINTERS },
                        onChooseModel = { place = Place.MODEL },
                        onTestPage = { start { model.printTestPage(printer.key) } },
                    )
                    // Also for a moment when a printer has been unplugged or forgotten.
                    else -> PrintersScreen(
                        state, model,
                        onBack = { place = Place.PRINT },
                        onSelected = { place = Place.PRINT },
                        onSetUp = ::setUp,
                        onTestFile = { start { model.printTestPage(FILE_PRINTER) } },
                    )
                }
            }
        }
    }
}
