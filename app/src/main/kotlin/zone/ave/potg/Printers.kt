// SPDX-License-Identifier: GPL-3.0-or-later
package zone.ave.potg

import android.content.Context
import android.hardware.usb.UsbDevice
import androidx.core.content.edit
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import zone.ave.potg.core.DeviceId
import zone.ave.potg.core.Driver
import zone.ave.potg.core.DriverChoice
import zone.ave.potg.core.Drivers
import zone.ave.potg.core.PrintOptions
import zone.ave.potg.core.Program

/** How to reach a printer. */
sealed interface Link {
    data class Usb(val device: UsbDevice) : Link
    data class Network(val printer: NetworkPrinter) : Link
}

data class Printer(
    /** Identifies the printer across restarts and reconnections. */
    val key: String,
    val name: String,
    val link: Link,
    /** False if Android has yet to ask the user about this USB device. */
    val permitted: Boolean,
    /** What the printer says about itself, or null if it has not been asked yet. */
    val deviceId: DeviceId?,
    val hasRaw: Boolean,
    val hasIpp: Boolean,
    val chosen: DriverChoice?,
    val candidates: List<DriverChoice>,
    /** See [PrintOptions.lightness]. Printers differ in how much their toner spreads, so each has its own. */
    val lightness: Int,
    val makesDots: Boolean,
    /** Also true if that is not known yet. */
    val hasColor: Boolean,
) {
    val driver get() = chosen ?: candidates.firstOrNull()

    val where
        get() = when (link) {
            is Link.Usb -> "USB"
            is Link.Network -> "Network, ${link.printer.endpoints.firstOrNull()?.host}"
        }

    /** Drivers that need no model, whether or not the printer claims to understand them. */
    val simpleDrivers
        get() = Driver.entries.filter {
            when (it) {
                in Drivers.WITH_MODELS -> false
                Driver.IPP -> hasIpp
                else -> hasRaw
            }
        }.map { DriverChoice(it) }
}

/** The drivers in this app and what they need to run. Loading takes a moment, so not for the main thread. */
object Catalog {
    @Volatile private var loaded: Drivers? = null

    fun drivers(context: Context): Drivers = loaded ?: synchronized(this) {
        loaded ?: Drivers.load(asset(context, "foo2zjs.tsv"), asset(context, "escpr.tsv"), asset(context, "hplip.tsv"), asset(context, "gutenprint.tsv")).also { loaded = it }
    }

    private fun asset(context: Context, name: String) = context.assets.open(name).bufferedReader().use { it.readText() }

    fun program(context: Context, name: String): Program {
        val environment = buildMap {
            // foo2zjs keeps pages in temporary files, and older Android versions have no usable default for this.
            put("TMPDIR", context.cacheDir.path)
            if (name == "gutenprint_filter") put("STP_DATA_PATH", gutenprintData(context).path)
        }
        return Program("${context.applicationInfo.nativeLibraryDir}/lib$name.so", environment)
    }

    /** Gutenprint reads its data from ordinary files, so they are copied out of the APK once per version. */
    private fun gutenprintData(context: Context): File = synchronized(this) {
        val updated = context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
        val target = File(context.noBackupFilesDir, "gutenprint-$updated")
        if (!target.exists()) {
            context.noBackupFilesDir.listFiles()?.filter { it.name.startsWith("gutenprint") }?.forEach { it.deleteRecursively() }
            val temporary = File(context.noBackupFilesDir, "gutenprint.tmp")
            copyAssets(context, "gutenprint", temporary)
            if (!temporary.renameTo(target)) throw java.io.IOException("Cannot unpack the driver's data")
        }
        return target
    }

    private fun copyAssets(context: Context, path: String, target: File) {
        val children = context.assets.list(path).orEmpty()
        if (children.isEmpty()) {
            context.assets.open(path).use { input -> target.outputStream().use { input.copyTo(it) } }
        } else {
            target.mkdirs()
            for (child in children) copyAssets(context, "$path/$child", File(target, child))
        }
    }
}

object Printers {
    fun prefs(context: Context) = context.getSharedPreferences("printers", Context.MODE_PRIVATE)

    /** USB printers that are plugged in, then network printers the user has added. */
    fun list(context: Context): List<Printer> =
        (UsbPrinters.list(context) + NetworkPrinters.saved(context).map { NetworkPrinters.describe(context, it) }).distinctBy { it.key }

    fun find(context: Context, key: String) = list(context).firstOrNull { it.key == key }

    fun chosenDriver(context: Context, key: String) =
        Catalog.drivers(context).restore(prefs(context).getString("driver/$key", null))

    /** What the user picked for this printer, or what suits its [driver]. */
    fun lightness(context: Context, key: String, driver: DriverChoice?) =
        prefs(context).getInt("lightness/$key", Catalog.drivers(context).defaultLightness(driver))
    fun setLightness(context: Context, key: String, value: Int) = prefs(context).edit { putInt("lightness/$key", value) }

    fun setDriver(context: Context, key: String, driver: DriverChoice?) = prefs(context).edit {
        if (driver == null) remove("driver/$key") else putString("driver/$key", driver.key)
    }
}
