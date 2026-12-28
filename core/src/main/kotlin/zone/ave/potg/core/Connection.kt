// SPDX-License-Identifier: GPL-3.0-or-later
package zone.ave.potg.core

import java.io.BufferedOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket
import java.net.SocketTimeoutException
import kotlin.concurrent.thread

/** An open connection to a printer, for use by one thread at a time. */
interface PrinterConnection : AutoCloseable {
    val output: OutputStream
    val input: InputStream

    /** The printer's own idea of what is wrong, or null. Not every printer reports this. */
    fun problem(): String?
}

/** A TCP connection to a printer that can be canceled and that notices when the printer stops taking data. */
class NetworkConnection(
    private val socket: Socket,
    private val cancelled: () -> Boolean,
    private val onStall: (String?) -> Unit,
) : PrinterConnection {
    /** When the write in progress began, or 0. Socket writes have no timeout of their own. */
    @Volatile private var writingSince = 0L
    @Volatile private var closed = false
    @Volatile private var gaveUp = false

    init {
        socket.soTimeout = POLL
        thread(name = "printer watchdog", isDaemon = true) {
            var stalled = false
            while (!closed) {
                Thread.sleep(500)
                if (closed) break
                val since = writingSince
                val waited = if (since == 0L) 0 else (System.nanoTime() - since) / 1_000_000
                if (waited > 3_000 && cancelled()) {
                    gaveUp = true
                    runCatching { socket.close() }
                    return@thread
                }
                if (waited > 5_000 != stalled) {
                    stalled = !stalled
                    onStall(if (stalled) "The printer is not taking data. Is it out of paper?" else null)
                }
            }
        }
    }

    override val output: OutputStream = object : OutputStream() {
        private val target = socket.getOutputStream()

        override fun write(b: Int) = write(byteArrayOf(b.toByte()))

        override fun write(b: ByteArray, off: Int, len: Int) {
            writingSince = System.nanoTime()
            try {
                target.write(b, off, len)
            } catch (e: IOException) {
                throw if (gaveUp) PrintCancelled() else ConnectionLost("Lost the connection to the printer", e)
            } finally {
                writingSince = 0
            }
        }

        override fun flush() = target.flush()
    }.let { BufferedOutputStream(it, 16384) }

    override val input: InputStream = object : InputStream() {
        private val source = socket.getInputStream()

        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 255
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val began = System.nanoTime()
            while (true) {
                try {
                    return source.read(b, off, len)
                } catch (_: SocketTimeoutException) {
                    val waited = (System.nanoTime() - began) / 1_000_000
                    // Not sooner when canceled: the reply says which job to cancel.
                    if (waited > REPLY_TIMEOUT) throw if (cancelled()) PrintCancelled() else IOException("The printer does not answer")
                } catch (e: IOException) {
                    throw ConnectionLost("Lost the connection to the printer", e)
                }
            }
        }
    }

    /**
     * Waits until the printer has taken everything and closes its side, which is the only sign of that on a raw
     * connection. Closing at once could lose what is still on its way. Some printers never close, so only up to [millis].
     */
    fun finish(millis: Long = FINISH_TIMEOUT) {
        output.flush()
        val began = System.nanoTime()
        val waited = { (System.nanoTime() - began) / 1_000_000 }
        val ignored = ByteArray(1024)
        try {
            socket.shutdownOutput()
            while (waited() < millis && !(cancelled() && waited() > 3_000)) {
                try {
                    if (socket.getInputStream().read(ignored) < 0) return
                } catch (_: SocketTimeoutException) {
                    // Nothing yet
                }
            }
        } catch (_: IOException) {
            // Many printers reset the connection when they are done with it.
        }
    }

    override fun problem(): String? = null

    override fun close() {
        closed = true
        socket.close()
    }

    companion object {
        private const val POLL = 500
        private const val FINISH_TIMEOUT = 30_000L
        private const val REPLY_TIMEOUT = 30_000L
    }
}
