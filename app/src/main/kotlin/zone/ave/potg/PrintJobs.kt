// SPDX-License-Identifier: GPL-3.0-or-later
package zone.ave.potg

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import zone.ave.potg.core.CaptEncoder
import zone.ave.potg.core.CaptModel
import zone.ave.potg.core.Driver
import zone.ave.potg.core.DriverChoice
import zone.ave.potg.core.Foo2zjsEncoder
import zone.ave.potg.core.EscprEncoder
import zone.ave.potg.core.GutenprintEncoder
import zone.ave.potg.core.HbpEncoder
import zone.ave.potg.core.HplipEncoder
import zone.ave.potg.core.IppClient
import zone.ave.potg.core.IppPrinter
import zone.ave.potg.core.PageEncoder
import zone.ave.potg.core.Pcl5Encoder
import zone.ave.potg.core.PostScriptEncoder
import zone.ave.potg.core.PageError
import zone.ave.potg.core.PrintCancelled
import zone.ave.potg.core.PrintOptions
import zone.ave.potg.core.RasterJob
import zone.ave.potg.core.RasterWindow
import zone.ave.potg.core.UrfCapabilities
import zone.ave.potg.core.UrfEncoder
import zone.ave.potg.core.pickResolution

/** The key of a pretend printer in debug builds that writes its data to files/output.prn. */
const val FILE_PRINTER = "file"

/** What the app shows about a job that was started in it, rather than from Android's print dialog. */
class OwnJob(val printer: String, val preview: Bitmap?, val isGray: Boolean)

data class JobState(
    val id: Int,
    val name: String,
    val page: Int = 0,
    val pages: Int = 0,
    /** How many pages have been sent completely. */
    val sent: Int = 0,
    val status: String? = null,
    /** The printer has stopped taking data, and [status] says why. */
    val stalled: Boolean = false,
    val result: Result? = null,
    val own: OwnJob? = null,
) {
    enum class Result { DONE, FAILED, CANCELLED }
}

/** Runs print jobs one at a time. */
object PrintJobs {
    class Job internal constructor(
        val id: Int,
        val printerKey: String,
        val options: PrintOptions,
        val fit: Boolean,
        /** Pages to print, or null for all of them. */
        val pages: List<Int>?,
        val own: OwnJob?,
        val document: () -> Document,
        val onFinished: (JobState) -> Unit,
    ) {
        internal val stop = AtomicBoolean()
        fun cancel() = stop.set(true)
    }

    private val executor = Executors.newSingleThreadExecutor { Thread(it, "print") }
    private val mutableState = MutableStateFlow<JobState?>(null)
    private val mutableMissed = MutableStateFlow<List<JobState>>(emptyList())
    private val jobs = LinkedHashMap<Int, Job>()
    private var nextId = 1

    /** The job being printed, or the last one. */
    val state: StateFlow<JobState?> = mutableState

    /** Failed jobs from the app that another job has replaced in [state] before the user could see it. */
    val missed: StateFlow<List<JobState>> = mutableMissed

    @Synchronized
    fun submit(
        context: Context,
        printerKey: String,
        options: PrintOptions,
        fit: Boolean,
        pages: List<Int>?,
        own: OwnJob? = null,
        onFinished: (JobState) -> Unit = {},
        document: () -> Document,
    ): Job {
        val job = Job(nextId++, printerKey, options, fit, pages, own, document, onFinished)
        jobs[job.id] = job
        val app = context.applicationContext
        if (jobs.size == 1) mutableState.value = JobState(job.id, options.jobName, status = "Starting", own = job.own)
        executor.execute { run(app, job) }
        return job
    }

    @Synchronized
    fun cancel(id: Int) {
        jobs[id]?.cancel()
    }

    @Synchronized
    fun isIdle() = jobs.isEmpty()

    /** Forgets the result of a job that is over. */
    fun dismiss(id: Int) {
        mutableMissed.update { missed -> missed.filter { it.id != id } }
        mutableState.update { if (it?.id == id && it.result != null) null else it }
    }

    private fun run(context: Context, job: Job) {
        mutableState.value = JobState(job.id, job.options.jobName, status = "Starting", own = job.own)
        val (result, message) = try {
            JobState.Result.DONE to print(context, job)
        } catch (_: PrintCancelled) {
            JobState.Result.CANCELLED to null
        } catch (e: Exception) {
            Log.w("potg", "Print job failed", e)
            JobState.Result.FAILED to (e.message ?: e.javaClass.simpleName)
        } catch (e: OutOfMemoryError) {
            Log.w("potg", "Print job failed", e)
            JobState.Result.FAILED to "Not enough memory. Try a lower quality."
        }
        val finished = mutableState.value!!.copy(status = message, stalled = false, result = result)
        val more = synchronized(this) {
            jobs.remove(job.id)
            jobs.isNotEmpty()
        }
        if (result == JobState.Result.FAILED && job.own != null) {
            if (more) mutableMissed.update { it + finished }
            PrintJobService.showFailure(context, finished)
        }
        mutableState.value = finished
        job.onFinished(finished)
    }

    /** Changes the state of [job], unless it is over. A connection may notice something just too late. */
    private fun update(job: Job, change: (JobState) -> JobState) =
        mutableState.update { if (it?.id == job.id && it.result == null) change(it) else it }

    /** Returns something the user should know although the job was sent, or null. */
    private fun print(context: Context, job: Job): String? {
        var note: String? = null
        val stopped = { job.stop.get() }
        val onPage = { done: Int, total: Int ->
            update(job) {
                it.copy(page = minOf(done + 1, total), pages = total, sent = done, status = if (done == total) "Waiting for the printer" else null)
            }
        }
        val onStatus = { text: String? -> update(job) { it.copy(status = text?.ifEmpty { null }) } }
        val onStall = { text: String? -> update(job) { it.copy(status = text, stalled = text != null) } }

        BitmapSource(job.document(), job.options.paper, job.fit).use { source ->
            val pages = job.pages ?: List(source.pageCount) { it }
            if (job.printerKey == FILE_PRINTER) {
                File(context.filesDir, "output.prn").outputStream().buffered().use {
                    RasterJob.write(it, HbpEncoder(job.options), source, pages, job.options, stopped, onPage)
                }
                return null
            }

            var printer = Printers.find(context, job.printerKey) ?: throw IOException("The printer is not connected")
            val options = job.options.copy(lightness = printer.lightness)
            when (val link = printer.link) {
                is Link.Usb -> {
                    if (!printer.permitted) onStatus("Waiting for permission to use the printer")
                    if (!UsbPrinters.ensurePermission(context, link.device, stopped)) {
                        throw if (stopped()) PrintCancelled() else IOException("No permission to use the printer")
                    }
                    printer = UsbPrinters.identify(context, link.device) ?: throw IOException("The printer is not connected")
                    val driver = driverOf(printer)
                    UsbPrinters.connect(context, link.device, driver.driver == Driver.IPP, stopped, onStall).use { connection ->
                        if (driver.driver == Driver.IPP) {
                            IppPrinter(IppClient(connection.input, connection.output))
                                .print(source, pages, options, stopped, onPage, onStatus)
                        } else {
                            val encoder = if (driver.driver == Driver.CAPT) {
                                CaptEncoder(options, CaptModel.of(driver.model!!), connection.input, stopped)
                            } else {
                                rawEncoder(context, driver, options, printer)
                            }
                            RasterJob.write(connection.output, encoder, source, pages, options, stopped, onPage)
                            // Some printers drop what they have not processed yet when the interface is released.
                            Thread.sleep(2000)
                            // If this was the last sheet, the printer is out of paper and yet the job is fine.
                            note = connection.problem()
                        }
                    }
                }
                is Link.Network -> {
                    val driver = driverOf(printer)
                    onStatus("Connecting")
                    if (driver.driver == Driver.IPP) {
                        connect(context, link.printer) { NetworkPrinters.openIpp(context, it, stopped, onStall) }.use { session ->
                            IppPrinter(session.client).print(source, pages, options, stopped, onPage, onStatus)
                        }
                    } else {
                        // Before connecting, as this may find that the options do not suit the printer.
                        val encoder = rawEncoder(context, driver, options, printer)
                        connect(context, link.printer) { NetworkPrinters.openRaw(it, stopped, onStall) }.use { connection ->
                            try {
                                RasterJob.write(connection.output, encoder, source, pages, options, stopped, onPage)
                            } catch (e: PageError) {
                                connection.finish(3000)
                                throw e
                            }
                            connection.finish()
                        }
                    }
                }
            }
        }
        return note
    }

    private fun driverOf(printer: Printer) = printer.driver
        ?: throw IOException("PrintOnTheGo does not know this printer's language. You can choose a driver by hand in the app.")

    /** Opens a connection, looking for the printer's new address if the old one does not work. */
    private fun <T> connect(context: Context, printer: NetworkPrinter, open: (NetworkPrinter) -> T): T = try {
        open(printer)
    } catch (e: IOException) {
        val moved = NetworkPrinters.refresh(context, printer)
        if (moved.endpoints == printer.endpoints) throw IOException("Cannot reach the printer: ${e.message}", e)
        open(moved)
    }

    /** The part of the paper that the printer's driver can print on, or null if it leaves that to the printer. */
    fun printableArea(context: Context, printer: Printer?, options: PrintOptions): RasterWindow? {
        val driver = if (printer == null) DriverChoice(Driver.HBP) else driverOf(printer)
        val window = when (driver.driver) {
            Driver.IPP -> return null
            Driver.HBP -> HbpEncoder(options).window
            Driver.CAPT -> CaptEncoder(options, CaptModel.of(driver.model!!), ByteArrayInputStream(ByteArray(0))).window
            else -> rawEncoder(context, driver, options, printer!!).window
        }
        val whole = window.x == 0 && window.y == 0 && window.height >= options.paper.heightPx(window.dpi) - 1
        return window.takeIf { !whole }
    }

    private fun rawEncoder(context: Context, choice: DriverChoice, options: PrintOptions, printer: Printer): PageEncoder =
        when (choice.driver) {
            Driver.HBP -> HbpEncoder(options)
            Driver.PCL5 -> Pcl5Encoder(options)
            Driver.POSTSCRIPT -> PostScriptEncoder(options, options.color)
            Driver.FOO2ZJS -> {
                val foo2zjs = Catalog.drivers(context).foo2zjs(options, choice.model!!)
                Foo2zjsEncoder(options, foo2zjs, Catalog.program(context, foo2zjs.program))
            }
            Driver.ESCPR -> EscprEncoder(options, Catalog.drivers(context).escpr.features(choice.model!!))
            Driver.HPLIP -> {
                val features = Catalog.drivers(context).hplip.features(choice.model!!)
                HplipEncoder(options, features, Catalog.program(context, "hpcups_filter"))
            }
            Driver.CAPT -> throw IOException("Canon CAPT printers only work over USB")
            Driver.GUTENPRINT -> GutenprintEncoder(options, choice.model!!, Catalog.program(context, "gutenprint_filter"))
            Driver.URF, Driver.IPP -> {
                val urf = UrfCapabilities(printer.deviceId?.urf)
                val dpi = pickResolution(options.dpi, urf.resolutions)
                UrfEncoder(options.copy(dpi = dpi), urf.color && (options.color || !urf.gray), urf.sheetBack, raw = true)
            }
        }
}
