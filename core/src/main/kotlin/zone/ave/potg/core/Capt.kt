// SPDX-License-Identifier: GPL-3.0-or-later
// A port of captdriver, Copyright (C) 2013 Alexey Galakhov and others.
package zone.ave.potg.core

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.time.LocalDateTime

/** What differs between the Canon lasers that captdriver knows. */
enum class CaptModel(val names: List<String>, internal val oldStatus: Boolean, internal val thick: Pair<Int, Int>, internal val plain: Int) {
    LBP2900(listOf("LBP2900"), true, 0x01 to 0x01, 0x00),
    LBP3000(listOf("LBP3000"), true, 0x01 to 0x01, 0x00),
    LBP3010(listOf("LBP3010", "LBP3018", "LBP3050"), false, 0x04 to 0x02, 0x01),
    LBP3100(listOf("LBP3100", "LBP3108", "LBP3150"), false, 0x04 to 0x02, 0x01),
    LBP6000(listOf("LBP6000", "LBP6018"), false, 0x04 to 0x02, 0x01);

    /** Printers of a family all report its members, as in "LBP6000/LBP6018". */
    val reportedName get() = "Canon ${names.joinToString("/")}"

    companion object {
        val models = entries.flatMap { family -> family.names.map { PrinterModel(Driver.CAPT, "Canon $it", "Canon $it") } }
        fun of(model: PrinterModel) = entries.first { family -> family.names.any { "Canon $it" == model.id } }
        val PAPERS = setOf(Paper.A4, Paper.A5, Paper.B5, Paper.LETTER, Paper.LEGAL, Paper.EXECUTIVE, Paper.DL, Paper.C5)
        val TYPES = listOf(MediaType.PLAIN, MediaType.THICK)
    }
}

/**
 * Canon lasers that only speak CAPT. Nearly every command has a reply that has to be read, and a page is only
 * done when the printer says so, which is why this needs to hear from the printer.
 */
class CaptEncoder(
    private val options: PrintOptions,
    private val model: CaptModel,
    private val input: InputStream,
    private val cancelled: () -> Boolean = { false },
    private val pause: (millis: Long) -> Unit = { Thread.sleep(it) },
) : PageEncoder {
    override val window: RasterWindow
    override val sheetBack = SheetBack.NORMAL
    private val paperCode: Int
    private val lineSize: Int

    init {
        paperCode = PAPER_CODES[options.paper] ?: throw IOException("This printer does not take ${options.paper.label} paper")
        if (options.duplex != Duplex.NONE) throw IOException("This printer cannot print on both sides")
        if (options.tray != Tray.AUTO) throw IOException("This printer has no tray \"${options.tray.label}\"")
        if (options.mediaType !in CaptModel.TYPES) throw IOException("This printer has no paper type \"${options.mediaType.label}\"")
        val (width, height) = AREAS[options.paper] ?: options.paper.run {
            (widthPx(DPI) - 236) / 32 * 32 to (heightPx(DPI) - 232) / 32 * 32
        }
        lineSize = width / 8
        window = RasterWindow(LEFT, TOP, width, height, DPI)
    }

    private lateinit var out: OutputStream
    private var started = false
    private var job = 0
    private var dataPackets = 0

    // What the printer last said about itself.
    private val status = IntArray(4)
    private var decoding = 0
    private var ejected = 0
    private var completed = 0
    private var received = 0

    override fun begin(out: OutputStream, totalPages: Int) {
        this.out = out
    }

    /** The whole page is compressed first, so that a page that cannot be read never reaches the printer. */
    override fun page(out: OutputStream, rows: Rows) {
        val gray = ByteArray(window.width)
        val bits = ByteArray(lineSize)
        val halftoner = Halftoner(window.width, options.halftone, options.lightness)
        val bands = mutableListOf<ByteArray>()
        for (top in 0 until window.height step BAND) {
            val lines = minOf(BAND, window.height - top)
            val band = ByteArray(lines * lineSize)
            for (i in 0 until lines) {
                rows.read(top + i, gray)
                halftoner.convert(gray, bits, top + i)
                bits.copyInto(band, i * lineSize)
            }
            bands += HiScoa(band, lineSize).compress()
        }
        if (!started) startJob()
        try {
            startPage()
            for (band in bands) for (start in band.indices step MAX_DATA) {
                if (++dataPackets % 16 == 0) waitWhile("busy") { quickStatus(); flag(0, BUSY) }
                send(PRINT_DATA, band.copyOfRange(start, minOf(start + MAX_DATA, band.size)))
            }
            finishPage()
        } catch (e: PrintCancelled) {
            giveUp(e)
        } catch (e: PaperOut) {
            giveUp(IOException("Out of paper. This page and any after it were not printed."))
        }
    }

    override fun abortPage(out: OutputStream) = Unit

    override fun end(out: OutputStream) {
        if (!started) return
        waitWhile("finishing", honorCancel = false) { readStatus(); completed != decoding }
        closeJob()
    }

    private fun startJob() {
        ask(IDENTIFY)
        pause(1000)
        readStatus()
        ask(RESERVE)
        val reply = ask(JOB_BEGIN, bytes(0, 0, 0x1e, 0, 0, 0, 0, 0))
        if (reply.size < 4) throw IOException("The printer sent an unexpected reply")
        started = true
        job = reply.word(2)
        if (model != CaptModel.LBP3000) {
            ask(PANEL, PANEL_IDLE)
            waitUntilReady()
        }
        if (model == CaptModel.LBP6000) {
            ask(SETUP_6000, bytes(1, 0))
            waitUntilReady()
        }
        describeJob(1, 0)
        // The LBP3000 hangs on its second job if asked to get ready any earlier.
        if (model == CaptModel.LBP3000) ask(SETUP_3000, bytes(0, 0))
        waitUntilReady()
    }

    private fun startPage() {
        readStatus()
        if (flag(0, ASLEEP)) {
            ask(START_1)
            ask(START_2)
            ask(START_3)
            waitUntilReady()
            ask(START_4, bytes(0xee, 0xdb, 0xea, 0xad, *IntArray(12)))
            waitUntilReady()
        }
        waitWhile("making room") { readStatus(); flag(0, BUFFER_FULL) }
        val (type, fuser) = if (options.mediaType == MediaType.THICK) model.thick else model.plain to 1
        val page = ByteArrayOutputStream().apply {
            write(bytes(0, 0, 0x30, 0x2a, paperCode, 0, 0, 0))
            write(bytes(0x1c, 0x1c, 0x1c, 0x1c, type, 0x11, 4, 0))
            write(bytes(1, 1, 2, if (options.tonerSave) 1 else 0, 0, 0))
            for (n in listOf(TOP, LEFT, lineSize, window.height, options.paper.widthPx(DPI), options.paper.heightPx(DPI))) word(n)
            write(bytes(0, 0, fuser, 0, 0, 0))
        }.toByteArray()
        send(
            SET_ALL,
            packet(SET_PAGE, page) + packet(SET_HISCOA, HiScoa.PARAMETERS) + packet(SET_1, NOTHING) + packet(SET_2, NOTHING),
        )
    }

    private fun finishPage() {
        send(PRINT_DATA_END, NOTHING)
        // Before that, the printer may still be talking about the previous page.
        pause(1000)
        waitWhile("reading the page") { readStatus(); received != decoding }
        val page = decoding
        describeJob(2, page)
        waitUntilReady()
        ask(FIRE, bytes(page, page shr 8))
        waitUntilReady()
        describeJob(6, page)
        waitWhile("printing") {
            readStatus()
            val running = flag(1, PRINTING or PROCESSING)
            if (ejected != page && !running && (flag(0, NO_PAPER) || flag(1, NO_PAPER_TOO))) throw PaperOut()
            ejected != page
        }
    }

    private fun closeJob() {
        describeJob(4, completed)
        ask(JOB_END, bytes(job, job shr 8))
        started = false
    }

    /** Ends the job at once. [RasterJob] does not call [end] after this. */
    private fun giveUp(reason: IOException): Nothing {
        try {
            readStatus()
            ask(PANEL, if (model.oldStatus) ByteArray(12) else PANEL_IDLE)
            closeJob()
        } catch (e: IOException) {
            reason.addSuppressed(e)
        }
        throw reason
    }

    /** Tells the printer how far the job is, in the way Canon's driver does, but without names. */
    private fun describeJob(stage: Int, page: Int) {
        val now = LocalDateTime.now()
        val year = now.year - 1900
        ask(
            JOB_SETUP,
            bytes(
                0, 0, 0, 0, page, page shr 8, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, stage, 1, job, job shr 8, 0xc4, 0xff, 0x88, 0xff,
                year, year shr 8, now.monthValue - 1, now.dayOfMonth, now.hour, now.minute, now.second, 1, *IntArray(40),
            ),
        )
    }

    private fun waitUntilReady() = waitWhile("getting ready") {
        if (model.oldStatus) quickStatus() else fullStatus()
        flag(0, BUSY)
    }

    private fun waitWhile(what: String, honorCancel: Boolean = true, waiting: () -> Boolean) {
        var seconds = 0
        while (waiting()) {
            if (honorCancel && cancelled()) throw PrintCancelled()
            if (++seconds > PATIENCE) throw IOException("The printer got stuck while $what")
            pause(1000)
        }
    }

    private fun readStatus() {
        if (model.oldStatus) {
            quickStatus()
            if (flag(0, MORE_TO_SAY)) fullStatus()
        } else {
            fullStatus()
        }
    }

    private fun quickStatus() = remember(ask(STATUS))
    private fun fullStatus() = remember(ask(FULL_STATUS))

    private fun remember(reply: ByteArray) {
        status[0] = reply.word(0)
        if (reply.size < 36) return
        for (i in 1..3) status[i] = reply.word(6 + 2 * i)
        decoding = reply.word(14)
        ejected = reply.word(18)
        completed = reply.word(20)
        received = reply.word(34)
    }

    private fun flag(word: Int, bits: Int) = status[word] and bits != 0

    private fun send(command: Int, data: ByteArray) {
        out.write(packet(command, data))
        out.flush()
    }

    /** Sends a command and returns what the printer replies, without the header. */
    private fun ask(command: Int, data: ByteArray = NOTHING): ByteArray {
        send(command, data)
        val reply = ByteArray(65536)
        var size = 0
        while (true) {
            // Replies come in two parts: the first six bytes, and then the rest if there is more.
            val n = input.read(reply, size, if (size < 6) 6 - size else reply.size - size)
            if (n <= 0) throw IOException("The printer does not answer")
            size += n
            if (size < 6) continue
            if (reply.word(0) != command) throw IOException("The printer sent an unexpected reply")
            val expected = reply.word(2)
            // Some firmware writes the size in decimal digits: 0x57 for 57.
            if (size == expected || size == expected.toString(16).toIntOrNull()) return reply.copyOfRange(4, size)
            if (size > expected) throw IOException("The printer sent an unexpected reply")
        }
    }

    private class PaperOut : IOException("Out of paper")

    private companion object {
        const val DPI = 600
        const val TOP = 120
        const val LEFT = 96
        const val BAND = 70
        const val MAX_DATA = 0xff00
        /** How long to wait for the printer to do any one thing, in seconds. */
        const val PATIENCE = 180

        const val STATUS = 0xe0a0
        const val FULL_STATUS = 0xa0a8
        const val IDENTIFY = 0xa1a1
        const val JOB_BEGIN = 0xa2a0
        const val RESERVE = 0xa3a2
        const val PRINT_DATA = 0xc0a0
        const val PRINT_DATA_END = 0xc0a4
        const val SET_PAGE = 0xd0a0
        const val SET_1 = 0xd0a1
        const val SET_2 = 0xd0a2
        const val SET_HISCOA = 0xd0a4
        const val SET_ALL = 0xd0a9
        const val START_2 = 0xe0a2
        const val START_1 = 0xe0a3
        const val START_3 = 0xe0a4
        const val START_4 = 0xe0a5
        const val SETUP_3000 = 0xe0a6
        const val FIRE = 0xe0a7
        const val JOB_END = 0xe0a9
        const val SETUP_6000 = 0xe0ba
        const val JOB_SETUP = 0xe1a1
        const val PANEL = 0xe1a2

        // The first word of the status.
        const val MORE_TO_SAY = 1 shl 8
        const val BUSY = 1 shl 7
        const val ASLEEP = 3 shl 4
        const val BUFFER_FULL = 1 shl 2
        const val NO_PAPER = 1 shl 1

        // The second word.
        const val NO_PAPER_TOO = 1 shl 14
        const val PROCESSING = 1 shl 7
        const val PRINTING = 1 shl 2

        val NOTHING = ByteArray(0)
        val PANEL_IDLE = bytes(0x13, *IntArray(15))

        val PAPER_CODES = mapOf(
            Paper.A4 to 0x02, Paper.A5 to 0x03, Paper.B5 to 0x07, Paper.EXECUTIVE to 0x0a, Paper.LEGAL to 0x0c,
            Paper.LETTER to 0x0d, Paper.C5 to 0x15, Paper.DL to 0x18,
        )

        /** Sizes that Canon's driver uses. Others are worked out from the size of the paper. */
        val AREAS = mapOf(
            Paper.A4 to (4736 to 6784), Paper.LETTER to (4864 to 6368),
            Paper.LEGAL to (4864 to 8192), Paper.EXECUTIVE to (4128 to 6080),
        )

        fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }
        fun ByteArray.word(at: Int) = (this[at].toInt() and 255) or (this[at + 1].toInt() and 255 shl 8)
        fun ByteArrayOutputStream.word(value: Int) = write(bytes(value, value shr 8))
        fun packet(command: Int, data: ByteArray): ByteArray {
            val size = data.size + 4
            return bytes(command, command shr 8, size, size shr 8) + data
        }
    }
}

/** Compresses one band of lines with Hi-SCoA, Canon's variant of LZ77. */
internal class HiScoa(private val band: ByteArray, private val lineSize: Int) {
    private val out = ByteArrayOutputStream()
    private var pending = 0
    private var pendingBits = 0
    private var bitCount = 0
    private var position = 0

    /** The last different bytes, the newest first. They can be repeated by their place in this list. */
    private val stash = ArrayDeque<Byte>()

    /** Where each of the commands copies from, as a distance back. 0 is unused. */
    private val distances = intArrayOf(lineSize, 0, lineSize - 7, 1, 0, 4)

    fun compress(): ByteArray {
        while (position < band.size) if (!copy()) {
            val byte = band[position++]
            val place = stash.indexOf(byte)
            if (place >= 0) {
                stash.removeAt(place)
                put(0x20 or (15 - place), 6)
            } else {
                if (stash.size == 16) stash.removeLast()
                if (byte == 0.toByte()) put(0xfd, 8) else put(0xd00 or (byte.toInt() and 255), 12)
            }
            stash.addFirst(byte)
        }
        put(0xfe, 8)
        put(0, 2)
        // Filled up to a multiple of four bytes, with four bytes more if it already is one.
        repeat(32 - bitCount % 32) { put(1, 1) }
        return out.toByteArray()
    }

    private fun copy(): Boolean {
        var best = -1
        var length = 1
        for (command in distances.indices) {
            if (distances[command] == 0) continue
            val n = match(distances[command])
            if (n > length) {
                best = command
                length = n
            }
        }
        if (best < 0) return false
        val blocks = length / 128
        if (blocks > 0) {
            val order = 31 - blocks.countLeadingZeroBits()
            put(0xfc, 8)
            put(order, 2)
            put(blocks.inv(), order)
        }
        put(-2, best + 1)
        if (best == 2) put(0, 1)
        when (val rest = length % 128) {
            0 -> put(0x3f, 6)
            1 -> put(0, 2)
            2 -> put(3, 3)
            3 -> put(2, 3)
            else -> {
                val order = 31 - rest.countLeadingZeroBits()
                put(-2, order)
                put(rest.inv(), order)
            }
        }
        if (best == 2) distances[2] = distances[0].also { distances[0] = distances[2] }
        if (best == 5) distances[5] = distances[3].also { distances[3] = distances[5] }
        position += length
        return true
    }

    /** How many bytes from here on, within the line, repeat what is [distance] bytes back. */
    private fun match(distance: Int): Int {
        if (position < distance) return 0
        val limit = minOf(position + 512 + 127, (position / lineSize + 1) * lineSize, band.size)
        var end = position
        while (end < limit && band[end] == band[end - distance]) end++
        return end - position
    }

    /** Writes the lowest [count] bits of [bits], the highest of them first. */
    private fun put(bits: Int, count: Int) {
        for (i in count - 1 downTo 0) {
            pending = pending shl 1 or (bits shr i and 1)
            bitCount++
            if (++pendingBits == 8) {
                out.write(pending xor 0x43)
                pending = 0
                pendingBits = 0
            }
        }
    }

    companion object {
        /** Tells the printer the [distances] above. */
        val PARAMETERS = byteArrayOf(1, 4, 1, 1, 0, -7, 0, 0)
    }
}
