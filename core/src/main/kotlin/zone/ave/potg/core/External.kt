// SPDX-License-Identifier: GPL-3.0-or-later
package zone.ave.potg.core

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.math.floor
import kotlin.math.ceil

/** A program to run: what to run, with which environment. */
class Program(val path: String, val environment: Map<String, String> = emptyMap()) {
    internal fun start(arguments: List<String>): Process = ProcessBuilder(listOf(path) + arguments).apply {
        environment()["LC_ALL"] = "C"
        environment().putAll(this@Program.environment)
    }.start()

    /** Runs the program to its end and returns what it printed. */
    fun output(vararg arguments: String): String {
        val process = start(arguments.toList())
        process.outputStream.close()
        val errors = Collector(process.errorStream)
        val text = process.inputStream.readBytes().decodeToString()
        if (process.waitFor() != 0) throw IOException(errors.text().ifEmpty { "The driver failed" })
        return text
    }
}

/** Reads a stream to its end in the background, keeping the start of it. */
private class Collector(input: InputStream) {
    private val kept = ByteArrayOutputStream()
    private val reader = thread(name = "driver messages") {
        val buffer = ByteArray(1024)
        runCatching {
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                if (kept.size() < 4000) kept.write(buffer, 0, n)
            }
        }
    }

    fun text(): String {
        reader.join(1000)
        return kept.toString("UTF-8").trim()
    }
}

/**
 * Prints through an external driver that reads pages from stdin and writes printer data to stdout.
 * Drivers run as processes of their own: they are old C code that may crash, exit or leak as it likes.
 */
abstract class ProcessEncoder(private val program: Program) : PageEncoder {
    override val sheetBack = SheetBack.NORMAL

    protected abstract fun arguments(): List<String>

    private var process: Process? = null
    private var pump: Thread? = null
    private var errors: Collector? = null
    @Volatile private var pumpError: Throwable? = null
    protected var rowsLeft = 0

    protected val input: OutputStream get() = stdin!!
    private var stdin: OutputStream? = null

    override fun begin(out: OutputStream, totalPages: Int) {
        val started = program.start(arguments())
        process = started
        stdin = started.outputStream.buffered(65536)
        errors = Collector(started.errorStream)
        pump = thread(name = "driver output") {
            try {
                val buffer = ByteArray(16384)
                while (true) {
                    val n = started.inputStream.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                }
            } catch (e: Throwable) {
                pumpError = e
                // Unblocks the thread that is feeding the driver.
                started.destroy()
            }
        }
    }

    protected abstract fun startPage()
    protected abstract fun writeRows(rows: Rows)

    /** Sends a row of nothing. */
    protected abstract fun writeBlankRow()

    override fun page(out: OutputStream, rows: Rows) = driver {
        rowsLeft = window.height
        startPage()
        writeRows(rows)
    }

    override fun abortPage(out: OutputStream) = driver { while (rowsLeft-- > 0) writeBlankRow() }

    protected open fun finish() = Unit

    override fun end(out: OutputStream) = driver {
        finish()
        input.close()
        pump!!.join()
        pumpError?.let { throw it }
        if (process!!.waitFor() != 0) throw IOException("exit status ${process!!.exitValue()}")
    }

    /** Runs [action], turning a broken pipe into the reason for it. */
    private fun driver(action: () -> Unit) {
        try {
            action()
        } catch (e: PrintCancelled) {
            throw e
        } catch (e: PageError) {
            throw e
        } catch (e: IOException) {
            pump?.join(2000)
            pumpError?.let { throw it }
            process?.waitFor(1, TimeUnit.SECONDS)
            throw IOException("The driver failed: ${errors?.text()?.ifEmpty { null } ?: e.message}", e)
        }
    }

    override fun close() {
        process?.destroy()
    }
}

/** Printers known to foo2zjs. The table is made by tools/foo2zjs-table.py, which describes its format. */
class Foo2zjsTable(text: String) {
    class Job(val program: String, val arguments: List<String>)

    private val rows = text.lineSequence().filter { it.isNotEmpty() }.map { it.split('\t') }.toList()
    private val jobs = rows.filter { it[0] == "P" }.associate { (it[1] to it[2]) to Job(it[3], it[4].split(' ')) }
    private val trays = rows.filter { it[0] == "S" }.associate { (it[1] to it[2]) to it[3] }
    private val types = rows.filter { it[0] == "T" }.associate { (it[1] to it[2]) to it[3] }
    private val printers = rows.filter { it[0] == "M" }.associateBy { it[1] }

    val models = printers.values.map { PrinterModel(Driver.FOO2ZJS, it[1], it[1], needsFirmware = 'F' in it[4]) }

    private fun profile(model: PrinterModel) = printers.getValue(model.id)[3]

    /** Make and model as the printer itself reports them, if known. */
    fun reportedName(model: PrinterModel) =
        printers.getValue(model.id)[2].ifEmpty { null }?.let { "${makeOf(model.name)} $it" }

    private fun makeOf(name: String) = MAKES.firstOrNull { name.startsWith(it) } ?: name.substringBefore(' ')

    fun trays(model: PrinterModel): List<Tray> =
        Tray.entries.filter { it == Tray.AUTO || (profile(model) to it.name) in trays }

    fun mediaTypes(model: PrinterModel): List<MediaType> =
        MediaType.entries.filter { it == MediaType.PLAIN || (profile(model) to it.name) in types }

    fun job(options: PrintOptions, model: PrinterModel): Job {
        val profile = profile(model)
        val job = jobs[profile to options.paper.name]
            ?: throw IOException("This printer does not take ${options.paper.label} paper")
        if (options.duplex != Duplex.NONE && 'D' !in printers.getValue(model.id)[4]) {
            throw IOException("This printer cannot print on both sides")
        }
        fun code(table: Map<Pair<String, String>, String>, name: String, what: String, default: String) =
            table[profile to name] ?: default.takeIf { name == Tray.AUTO.name || name == MediaType.PLAIN.name }
                ?: throw IOException("This printer has no $what")
        val tray = code(trays, options.tray.name, "tray \"${options.tray.label}\"", trays[profile to Tray.TRAY1.name] ?: "1")
        val type = code(types, options.mediaType.name, "paper type \"${options.mediaType.label}\"", "1")
        return Job(job.program, job.arguments.map {
            it.replace("{d}", "${options.duplex.ordinal + 1}").replace("{s}", tray).replace("{m}", type)
        })
    }

    private companion object {
        val MAKES = listOf("KONICA MINOLTA", "Fuji Xerox")
    }
}

/** HP, Samsung, Xerox, Konica Minolta and Oki lasers that leave all the work to the computer. Mono only. */
class Foo2zjsEncoder(private val options: PrintOptions, private val job: Foo2zjsTable.Job, program: Program) :
    ProcessEncoder(program) {
    private val pixelsWide: Int
    private val stretch: Int
    override val window: RasterWindow

    init {
        val (x, y) = job.arguments.first { it.startsWith("-r") }.drop(2).split('x').map { it.toInt() }
        val (width, height) = job.arguments.first { it.startsWith("-g") }.drop(2).split('x').map { it.toInt() }
        // Some printers want 1200x600 dpi. They get 600x600 with every pixel doubled.
        stretch = x / y
        pixelsWide = width
        window = RasterWindow(0, 0, width / stretch, height, y)
    }

    override fun arguments() = job.arguments

    override fun startPage() = input.ascii("P4\n$pixelsWide ${window.height}\n")

    override fun writeRows(rows: Rows) {
        val gray = ByteArray(window.width)
        val bits = ByteArray((window.width + 7) / 8)
        val wide = ByteArray((pixelsWide + 7) / 8)
        val halftoner = Halftoner(window.width, options.halftone, options.lightness)
        for (y in 0 until window.height) {
            rows.read(y, gray)
            halftoner.convert(gray, bits, y)
            if (stretch == 1) {
                input.write(bits)
            } else {
                for (i in wide.indices) {
                    val nibble = bits[i / 2].toInt() shr (if (i % 2 == 0) 4 else 0) and 15
                    wide[i] = DOUBLED[nibble].toByte()
                }
                input.write(wide)
            }
            rowsLeft--
        }
    }

    override fun writeBlankRow() = input.write(ByteArray((pixelsWide + 7) / 8))

    private companion object {
        /** 0b1010 becomes 0b11001100. */
        val DOUBLED = IntArray(16) { n -> (0..3).sumOf { bit -> if (n shr bit and 1 == 1) 3 shl (2 * bit) else 0 } }
    }
}

/** Inkjets from Epson and Canon, and printers of many makes that speak PCL. */
class GutenprintEncoder(private val options: PrintOptions, private val model: PrinterModel, program: Program) :
    ProcessEncoder(program) {
    private val choices = HashMap<String, MutableList<String>>()
    override val window: RasterWindow
    override val channels: Int

    init {
        val description = program.output("describe", model.id, options.paper.ps)
        var area = listOf<Double>()
        for (line in description.lines()) {
            val fields = line.split('\t')
            if (fields[0] == "Area") area = fields.drop(1).map { it.toDouble() }
            else if (fields.size > 1) choices.getOrPut(fields[0]) { mutableListOf() } += fields[1]
        }
        if (area.size != 4 || area[2] - area[0] < 36 || area[3] - area[1] < 36) throw IOException("The driver failed")
        val (left, top, right, bottom) = area.map { it * options.dpi / 72 }
        window = RasterWindow(
            floor(left).toInt(), floor(top).toInt(), ceil(right - left).toInt(), ceil(bottom - top).toInt(), options.dpi,
        )
        channels = if (options.color && "Color" in choices["PrintingMode"].orEmpty()) 3 else 1
    }

    private fun choose(option: String, names: List<String>, what: String): String {
        val found = names.firstOrNull { it in choices[option].orEmpty() } ?: throw IOException("This printer has no $what")
        return "$option=$found"
    }

    override fun arguments() = buildList {
        add("print")
        add(model.id)
        add("${window.width}")
        add("${window.height}")
        add("$channels")
        add("PageSize=${options.paper.ps}")
        when (options.duplex) {
            Duplex.NONE -> Unit
            Duplex.LONG_EDGE -> add(choose("Duplex", listOf("DuplexNoTumble"), "two-sided printing"))
            Duplex.SHORT_EDGE -> add(choose("Duplex", listOf("DuplexTumble"), "two-sided printing"))
        }
        if (options.tray != Tray.AUTO) add(choose("InputSlot", options.tray.gutenprint, "tray \"${options.tray.label}\""))
        val types = choices["MediaType"].orEmpty()
        if (options.mediaType != MediaType.PLAIN) {
            add(choose("MediaType", options.mediaType.gutenprint, "paper type \"${options.mediaType.label}\""))
        } else if ("Plain" in types) {
            add("MediaType=Plain")
        }
        val photo = options.mediaType == MediaType.GLOSSY_PHOTO || options.mediaType == MediaType.MATTE_PHOTO
        val quality = when {
            options.dpi < 600 || options.tonerSave -> listOf("Draft", "Economy", "Standard")
            photo -> listOf("Photo", "High", "Standard")
            else -> listOf("Standard")
        }
        quality.firstOrNull { it in choices["Quality"].orEmpty() }?.let { add("Quality=$it") }
    }

    override fun startPage() = input.write('P'.code)

    override fun writeRows(rows: Rows) {
        val row = ByteArray(window.width * channels)
        for (y in 0 until window.height) {
            rows.read(y, row)
            input.write(row)
            rowsLeft--
        }
    }

    override fun writeBlankRow() = input.write(ByteArray(window.width * channels) { -1 })

    override fun finish() = input.write('E'.code)
}
