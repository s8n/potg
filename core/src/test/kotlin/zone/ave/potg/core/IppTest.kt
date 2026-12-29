// SPDX-License-Identifier: GPL-3.0-or-later
package zone.ave.potg.core

import org.junit.Assert.*
import org.junit.Test

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException

class IppTest {
    private class Reply(val status: Int) {
        val out = ByteArrayOutputStream()

        init {
            out.write(byteArrayOf(1, 1, (status shr 8).toByte(), status.toByte(), 0, 0, 0, 1, 1))
        }

        fun value(tag: Int, name: String, value: ByteArray) = apply {
            out.write(tag)
            out.write(0)
            out.write(name.length)
            out.write(name.toByteArray())
            out.write(0)
            out.write(value.size)
            out.write(value)
        }

        fun text(tag: Int, name: String, vararg values: String) =
            apply { values.forEachIndexed { i, v -> value(tag, if (i == 0) name else "", v.toByteArray()) } }

        fun int(tag: Int, name: String, v: Int) =
            value(tag, name, byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte()))

        fun bytes(): ByteArray = out.toByteArray() + 3
    }

    private fun http(body: ByteArray) =
        "HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\n\r\n".toByteArray() + body

    private fun chunked(body: ByteArray) =
        "HTTP/1.1 100 Continue\r\n\r\nHTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n5\r\n".toByteArray() +
            body.copyOf(5) + "\r\n${(body.size - 5).toString(16)}\r\n".toByteArray() + body.drop(5).toByteArray() +
            "\r\n0\r\n\r\n".toByteArray()

    private fun printerReply() = Reply(0)
        .text(0x49, "document-format-supported", "application/octet-stream", "image/urf")
        .value(0x34, "media-col-default", ByteArray(0))
        .text(0x4a, "", "media-size")
        .value(0x34, "", ByteArray(0))
        .text(0x4a, "", "x-dimension")
        .int(0x21, "", 21000)
        .value(0x37, "", ByteArray(0))
        .value(0x37, "", ByteArray(0))
        .text(0x44, "urf-supported", "W8", "RS300", "DM3")
        .text(0x44, "sides-supported", "one-sided", "two-sided-long-edge")
        .bytes()

    private fun job(state: Int) = Reply(0).int(0x21, "job-id", 7).int(0x23, "job-state", state)
        .text(0x44, "job-state-reasons", "document-format-error").bytes()

    private val white = PageSource { _, _, _, _ -> Rows { _, row -> row.fill(-1) } }

    private fun run(vararg replies: ByteArray, options: PrintOptions = defaults, cancelled: () -> Boolean = { false }): String {
        val sent = ByteArrayOutputStream()
        val input = ByteArrayInputStream(replies.fold(ByteArray(0)) { a, b -> a + b })
        try {
            IppPrinter(IppClient(input, sent)).print(
                white, listOf(0, 1), options, cancelled, pollMillis = 1,
            )
        } finally {
            last = sent.toString("ISO-8859-1")
        }
        assertEquals("all replies were read", 0, input.available())
        return last
    }

    private var last = ""

    private val defaults = PrintOptions(duplex = Duplex.LONG_EDGE, paper = Paper.A6)

    @Test
    fun `asks for a tray and paper type`() {
        val printer = Reply(0).text(0x49, "document-format-supported", "image/urf")
            .text(0x44, "media-source-supported", "auto", "main", "manual").text(0x44, "media-type-supported", "stationery", "labels").bytes()
        val options = defaults.copy(tray = Tray.TRAY1, mediaType = MediaType.LABELS)
        val sent = run(http(printer), http(job(9)), http(job(9)), options = options)
        assertTrue(sent.contains("media-source") && sent.contains("\u0004main") && sent.contains("\u0006labels"))
        // 105 mm, as a member of the collection
        assertTrue(sent.contains("x-dimension\u0021\u0000\u0000\u0000\u0004\u0000\u0000\u0029\u0004"))
        val missing = assertThrows(IOException::class.java) { run(http(printer), options = options.copy(tray = Tray.TRAY3)) }
        assertTrue(missing.message!!.contains("Tray 3"))
    }

    @Test
    fun `asks for the real size if the printer knows how`() {
        fun send(vararg scaling: String): String {
            val printer = Reply(0).text(0x49, "document-format-supported", "image/urf").text(0x44, "print-scaling-supported", *scaling).bytes()
            return run(http(printer), http(job(9)), http(job(9)))
        }
        assertTrue(send("auto", "fit", "none").contains("print-scaling\u0000\u0004none"))
        assertFalse(send("auto", "fit").contains("print-scaling"))
    }

    @Test
    fun `prints and waits for the job`() {
        val sent = run(chunked(printerReply()), http(job(3)), http(job(5)), http(Reply(0).bytes()), http(job(9)))
        assertTrue(sent.contains("image/urf"))
        assertTrue(sent.contains("two-sided-long-edge"))
        assertTrue(sent.contains("iso_a6_105x148mm"))
        // 300 dpi was picked from urf-supported, not the 600 dpi asked for.
        val header = sent.indexOf("UNIRAST") + 12
        assertEquals(300, sent[header + 22].code * 256 + sent[header + 23].code)
    }

    @Test
    fun `reports rejected and aborted jobs`() {
        val rejected = assertThrows(IOException::class.java) { run(http(printerReply()), http(Reply(0x040a).bytes())) }
        assertTrue(rejected.message!!.contains("0x040a"))
        val aborted = assertThrows(IOException::class.java) { run(http(printerReply()), http(job(3)), http(job(8))) }
        assertTrue(aborted.message!!, aborted.message!!.endsWith(": document format"))
    }

    @Test
    fun `a job canceled at the printer is a failure`() {
        val error = assertThrows(IOException::class.java) { run(http(printerReply()), http(job(3)), http(job(7))) }
        assertFalse(error is PrintCancelled)
        assertEquals("The job was canceled at the printer: document format", error.message)
    }

    @Test
    fun `refuses paper the printer does not take`() {
        fun printer(vararg media: String) =
            http(Reply(0).text(0x49, "document-format-supported", "image/urf").text(0x44, "media-supported", *media).bytes())
        val error = assertThrows(IOException::class.java) { run(printer("iso_a4_210x297mm", "custom_min_76x127mm")) }
        assertEquals("The printer does not take A6 paper", error.message)
        for (media in listOf("iso_a6_105x148mm", "custom_a6_4.13x5.83in", "custom_max_215.9x355.6mm", "iso-a4")) {
            run(printer("na_letter_8.5x11in".takeIf { media != "iso-a4" } ?: media, media), http(job(9)), http(job(9)))
        }
    }

    @Test(timeout = 20_000)
    fun `gives up on endless replies`() {
        for (nonsense in listOf("\r\n", "HTTP/1.1 100 Continue\r\n\r\n")) {
            var at = 0
            val endless = object : java.io.InputStream() {
                override fun read() = nonsense[at++ % nonsense.length].code
            }
            val client = IppClient(endless, ByteArrayOutputStream(), replyMillis = 200)
            val error = assertThrows(IOException::class.java) { client.request(IppClient.GET_PRINTER_ATTRIBUTES) }
            assertEquals("The printer's reply takes too long", error.message)
        }
    }

    @Test
    fun `cancelling finishes the request and cancels the job`() {
        var polls = 0
        assertThrows(PrintCancelled::class.java) {
            run(http(printerReply()), http(job(3)), http(Reply(0).bytes()), cancelled = { ++polls > 50 })
        }
        assertTrue(last.contains("0\r\n\r\nPOST"))
        assertTrue(last.contains("\u0001\u0001\u0000\u0008"))
    }
}
