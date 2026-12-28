// SPDX-License-Identifier: GPL-3.0-or-later
package zone.ave.potg.core

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** Printers that behave badly, on real sockets. */
class ConnectionTest {
    private val server = ServerSocket(0, 5, InetAddress.getLoopbackAddress())
    private val operations = CopyOnWriteArrayList<Int>()

    @After
    fun close() = server.close()

    private fun socket() = Socket(server.inetAddress, server.localPort)

    private fun reply(vararg attributes: ByteArray) =
        attributes.fold(byteArrayOf(1, 1, 0, 0, 0, 0, 0, 1, 1)) { a, b -> a + b } + 3

    private fun text(tag: Int, name: String, value: String) =
        byteArrayOf(tag.toByte(), 0, name.length.toByte()) + name.toByteArray() + byteArrayOf(0, value.length.toByte()) + value.toByteArray()

    private fun int(name: String, value: Int) =
        byteArrayOf(0x21, 0, name.length.toByte()) + name.toByteArray() + byteArrayOf(0, 4, 0, 0, 0, value.toByte())

    private fun readLine(input: DataInputStream): String? {
        val line = StringBuilder()
        while (true) {
            val b = input.read()
            if (b < 0) return null
            if (b == 10) return line.toString().trimEnd('\r')
            line.append(b.toChar())
        }
    }

    /** Reads one request and returns its operation, or null at the end of the connection. */
    private fun readRequest(input: DataInputStream): Int? {
        val headers = generateSequence { readLine(input) }.takeWhile { it.isNotEmpty() }.toList()
        if (headers.isEmpty()) return null
        val length = headers.firstOrNull { it.startsWith("Content-Length") }?.substringAfter(": ")?.toInt()
        val body = ByteArrayOutputStream()
        if (length != null) body.write(ByteArray(length).also(input::readFully)) else while (true) {
            val size = readLine(input)!!.toInt(16)
            body.write(ByteArray(size).also(input::readFully))
            readLine(input)
            if (size == 0) break
        }
        return body.toByteArray()[3].toInt()
    }

    /** [answer] gets how many requests came before; it returns whether to reply and whether to keep the connection. */
    private fun printer(header: String = "", answer: (operation: Int, before: Int) -> Pair<Boolean, Boolean>) = thread(isDaemon = true) {
        while (!server.isClosed) {
            val client = runCatching { server.accept() }.getOrNull() ?: break
            client.use {
                val input = DataInputStream(it.getInputStream().buffered())
                while (true) {
                    val operation = readRequest(input) ?: break
                    val (reply, keep) = answer(operation, operations.size)
                    operations += operation
                    if (reply) {
                        val body = when (operation) {
                            IppClient.GET_PRINTER_ATTRIBUTES -> reply(text(0x49, "document-format-supported", "image/urf"), text(0x44, "urf-supported", "RS300"))
                            IppClient.PRINT_JOB -> reply(int("job-id", 7))
                            else -> reply(int("job-state", if (operations.count { o -> o == operation } > 1) 9 else 5))
                        }
                        it.getOutputStream().write("HTTP/1.1 200 OK\r\n${header}Content-Length: ${body.size}\r\n\r\n".toByteArray() + body)
                    }
                    if (!keep) break
                }
            }
        }
    }

    private val white = PageSource { _, _, _, _ -> Rows { _, row -> row.fill(-1) } }

    private fun print(source: PageSource = white, cancelled: () -> Boolean = { false }) {
        var connection = NetworkConnection(socket(), cancelled) {}
        val client = IppClient(connection.input, connection.output) {
            connection.close()
            connection = NetworkConnection(socket(), cancelled) {}
            connection.input to connection.output
        }
        try {
            IppPrinter(client).print(source, listOf(0), PrintOptions(paper = Paper.A6), cancelled, pollMillis = 1)
        } finally {
            connection.close()
        }
    }

    private fun jobs() = operations.count { it == IppClient.PRINT_JOB }

    @Test(timeout = 20_000)
    fun `prints to a printer that closes after every reply`() {
        printer { _, _ -> true to false }
        print()
        assertEquals(1, jobs())
        assertEquals(2, operations.count { it == IppClient.GET_JOB_ATTRIBUTES })
    }

    @Test(timeout = 20_000)
    fun `prints to a printer that says it will close`() {
        printer("Connection: close\r\n") { _, _ -> true to false }
        print()
        assertEquals(1, jobs())
    }

    @Test(timeout = 20_000)
    fun `an accepted job has not failed when the printer goes away`() {
        printer { operation, _ -> (operation != IppClient.GET_JOB_ATTRIBUTES) to false }
        print()
        assertEquals(1, jobs())
    }

    @Test(timeout = 20_000)
    fun `never sends a job again by itself`() {
        printer { operation, _ -> (operation != IppClient.PRINT_JOB) to false }
        val error = assertThrows(IOException::class.java) { print() }
        assertTrue(error.message!!, "Check if it printed" in error.message!!)
        assertEquals(1, jobs())
    }

    @Test(timeout = 20_000)
    fun `cancels the job when a page cannot be read`() {
        printer { _, _ -> true to true }
        val error = assertThrows(PageError::class.java) { print({ _, _, _, _ -> throw IOException("damaged") }) }
        assertEquals("Page 1 cannot be read: damaged", error.message)
        assertEquals(IppClient.CANCEL_JOB, operations.last())
    }

    @Test(timeout = 20_000)
    fun `cancels the job even if the printer is slow to name it`() {
        val cancelled = AtomicBoolean()
        printer { operation, _ ->
            if (operation == IppClient.PRINT_JOB) Thread.sleep(4500)
            true to true
        }
        val source = PageSource { _, _, _, _ -> Rows { y, row ->
            row.fill(-1)
            if (y == 100) cancelled.set(true)
        } }
        assertThrows(PrintCancelled::class.java) { print(source, cancelled::get) }
        // The printer notes a request after it has answered it.
        Thread.sleep(200)
        assertEquals(IppClient.CANCEL_JOB, operations.last())
    }

    @Test(timeout = 20_000)
    fun `a raw job is over when the printer has read it all`() {
        val data = ByteArray(300_000) { it.toByte() }
        val received = ByteArrayOutputStream()
        thread(isDaemon = true) {
            server.accept().use {
                // Messages that nobody reads must not break the connection.
                it.getOutputStream().write("@PJL USTATUS\r\n".toByteArray())
                Thread.sleep(1000)
                it.getInputStream().copyTo(received)
                Thread.sleep(300)
            }
        }
        NetworkConnection(socket(), { false }) {}.use {
            it.output.write(data)
            it.finish()
        }
        assertArrayEquals(data, received.toByteArray())
    }

    @Test(timeout = 20_000)
    fun `does not wait forever for a printer that never closes`() {
        thread(isDaemon = true) {
            val client = server.accept()
            Thread.sleep(15_000)
            client.close()
        }
        val began = System.nanoTime()
        NetworkConnection(socket(), { false }) {}.use { it.finish(1000) }
        assertTrue((System.nanoTime() - began) / 1_000_000 in 900..4000)
    }

    @Test(timeout = 20_000)
    fun `says nothing after it was closed`() {
        val said = CopyOnWriteArrayList<String?>()
        thread(isDaemon = true) {
            val client = server.accept()
            Thread.sleep(6300)
            client.setSoLinger(true, 0)
            client.close()
        }
        val connection = NetworkConnection(socket(), { false }) { said += it }
        assertThrows(ConnectionLost::class.java) { repeat(10_000) { connection.output.write(ByteArray(65536)) } }
        connection.close()
        Thread.sleep(1000)
        assertEquals(listOf("The printer is not taking data. Is it out of paper?"), said.toList())
    }
}
