// SPDX-License-Identifier: GPL-3.0-or-later
package zone.ave.potg.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

class IppResponse(val status: Int, private val attributes: Map<String, List<Any>>) {
    val ok get() = status < 0x0100

    fun strings(name: String): List<String> = attributes[name].orEmpty().filterIsInstance<String>()
    fun string(name: String) = strings(name).firstOrNull()
    fun int(name: String) = attributes[name].orEmpty().filterIsInstance<Int>().firstOrNull()

    /** Horizontal resolutions in dpi. */
    fun resolutions(name: String): List<Int> = attributes[name].orEmpty().filterIsInstance<Resolution>().map { it.dpi }

    data class Resolution(val dpi: Int)
}

/** The connection broke or was closed, as opposed to the printer answering that something is wrong. */
class ConnectionLost(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * IPP over HTTP/1.1 on a pair of streams, enough to print to one printer. Printers may close the connection
 * after any reply. [reconnect] opens another one; without it, as over USB, there is only the one.
 */
class IppClient(
    input: InputStream,
    private var out: OutputStream,
    private val host: String = "localhost",
    private val path: String = "/ipp/print",
    private val scheme: String = "ipp",
    private val replyMillis: Long = 120_000,
    private val reconnect: (() -> Pair<InputStream, OutputStream>)? = null,
) {
    private var input = input.buffered()
    private var requestId = 0
    private var used = false
    private var closing = false

    /** When to give up on the reply being read. Each read has its own timeout, but a printer could send nonsense forever. */
    private var deadline = 0L

    /**
     * If the connection breaks, the request is sent again on a new one, but never with a [document], as that
     * could print twice. Documents get a new connection from the start, so that they do not meet a dead one.
     */
    fun request(
        operation: Int,
        operationAttributes: IppWriter.() -> Unit = {},
        jobAttributes: (IppWriter.() -> Unit)? = null,
        document: ((OutputStream) -> Unit)? = null,
    ): IppResponse {
        val exchange = { exchange(operation, operationAttributes, jobAttributes, document) }
        if (closing || (document != null && used)) renew()
        return try {
            exchange()
        } catch (e: ConnectionLost) {
            if (reconnect == null || document != null) throw e
            renew()
            exchange()
        }
    }

    private fun renew() {
        val (newInput, newOut) = reconnect?.invoke() ?: return
        input = newInput.buffered()
        out = newOut
        used = false
        closing = false
    }

    private fun exchange(
        operation: Int,
        operationAttributes: IppWriter.() -> Unit,
        jobAttributes: (IppWriter.() -> Unit)?,
        document: ((OutputStream) -> Unit)?,
    ): IppResponse {
        used = true
        val writer = IppWriter(operation, ++requestId, "$scheme://$host$path")
        writer.operationAttributes()
        if (jobAttributes != null) {
            writer.group(IppWriter.JOB)
            writer.jobAttributes()
        }
        val body = writer.finish()

        val length = if (document == null) "Content-Length: ${body.size}" else "Transfer-Encoding: chunked"
        out.ascii(
            "POST $path HTTP/1.1\r\nHost: $host\r\nUser-Agent: potg\r\n" +
                "Content-Type: application/ipp\r\n$length\r\n\r\n",
        )
        if (document == null) {
            out.write(body)
        } else {
            val chunked = ChunkedOutput(out)
            chunked.write(body)
            document(chunked)
            chunked.finish()
        }
        out.flush()
        return parse(readHttpBody())
    }

    private fun readLine(): String {
        val line = ByteArrayOutputStream()
        while (true) {
            checkDeadline()
            val b = input.read()
            if (b < 0) throw ConnectionLost("The printer closed the connection")
            if (b == '\n'.code) return line.toString("ISO-8859-1").trimEnd('\r')
            line.write(b)
            if (line.size() > 16384) throw IOException("The printer sent an invalid reply")
        }
    }

    private fun checkDeadline() {
        if (System.nanoTime() - deadline > 0) throw IOException("The printer's reply takes too long")
    }

    private fun readHttpBody(): ByteArray {
        deadline = System.nanoTime() + replyMillis * 1_000_000
        while (true) {
            var statusLine = readLine()
            while (statusLine.isBlank()) statusLine = readLine()
            val code = statusLine.split(' ').getOrNull(1)?.toIntOrNull()
                ?: throw IOException("The printer sent an invalid reply: $statusLine")
            val headers = HashMap<String, String>()
            while (true) {
                val line = readLine()
                if (line.isEmpty()) break
                headers[line.substringBefore(':').trim().lowercase()] = line.substringAfter(':').trim()
            }
            if (code in 100..199) continue
            val connection = headers["connection"].orEmpty()
            closing = connection.contains("close", ignoreCase = true) ||
                (statusLine.startsWith("HTTP/1.0") && !connection.contains("keep-alive", ignoreCase = true))
            val body = if (headers["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true) {
                readChunks()
            } else {
                val size = headers["content-length"]?.toIntOrNull() ?: 0
                if (size !in 0..MAX_REPLY) throw IOException("The printer's reply is too large")
                readFully(size)
            }
            if (code != 200) throw IOException("The printer refused the request: $statusLine")
            return body
        }
    }

    private fun readChunks(): ByteArray {
        val body = ByteArrayOutputStream()
        while (true) {
            val size = readLine().substringBefore(';').trim().toIntOrNull(16)
                ?: throw IOException("The printer sent an invalid chunk")
            if (size < 0 || body.size() + size > MAX_REPLY) throw IOException("The printer's reply is too large")
            if (size == 0) {
                while (readLine().isNotEmpty()) Unit
                return body.toByteArray()
            }
            body.write(readFully(size))
            readLine()
        }
    }

    private fun readFully(size: Int): ByteArray {
        val data = ByteArray(size)
        var done = 0
        while (done < size) {
            checkDeadline()
            val n = input.read(data, done, size - done)
            if (n < 0) throw ConnectionLost("The printer closed the connection")
            done += n
        }
        return data
    }

    companion object {
        const val PRINT_JOB = 0x0002
        const val CANCEL_JOB = 0x0008
        const val GET_JOB_ATTRIBUTES = 0x0009
        const val GET_PRINTER_ATTRIBUTES = 0x000B
        private const val MAX_REPLY = 4 shl 20

        internal fun parse(body: ByteArray): IppResponse {
            val data = DataInputStream(ByteArrayInputStream(body))
            data.readShort() // version
            val status = data.readUnsignedShort()
            data.readInt() // request id
            val attributes = LinkedHashMap<String, MutableList<Any>>()
            var name = ""
            var depth = 0
            while (true) {
                val tag = data.read()
                if (tag < 0 || tag == 3) break
                if (tag < 0x10) continue
                val attributeName = String(ByteArray(data.readUnsignedShort()).also(data::readFully), Charsets.UTF_8)
                val value = ByteArray(data.readUnsignedShort()).also(data::readFully)
                if (tag == 0x37) depth-- // endCollection
                // Members of collections are skipped; nothing here needs them.
                if (depth == 0 && tag != 0x37) {
                    if (attributeName.isNotEmpty()) name = attributeName
                    decode(tag, value)?.let { attributes.getOrPut(name) { mutableListOf() }.add(it) }
                }
                if (tag == 0x34) depth++ // begCollection
            }
            return IppResponse(status, attributes)
        }

        private fun decode(tag: Int, value: ByteArray): Any? {
            fun int(at: Int) = value.drop(at).take(4).fold(0) { sum, b -> (sum shl 8) or (b.toInt() and 255) }
            return when (tag) {
                0x21, 0x23 -> if (value.size == 4) int(0) else null
                0x22 -> value.firstOrNull()?.let { it != 0.toByte() }
                0x32 -> if (value.size != 9) null else {
                    val perCm = value[8].toInt() == 4
                    IppResponse.Resolution(if (perCm) (int(0) * 2.54).toInt() else int(0))
                }
                in 0x41..0x49 -> String(value, Charsets.UTF_8)
                else -> null
            }
        }
    }
}

class IppWriter internal constructor(operation: Int, requestId: Int, printerUri: String) {
    private val bytes = ByteArrayOutputStream()

    init {
        bytes.write(byteArrayOf(1, 1)) // IPP 1.1
        short(operation)
        int(requestId)
        group(OPERATION)
        value(0x47, "attributes-charset", "utf-8")
        value(0x48, "attributes-natural-language", "en")
        value(0x45, "printer-uri", printerUri)
        value(0x42, "requesting-user-name", "PrintOnTheGo")
    }

    private fun short(v: Int) {
        bytes.write(v shr 8)
        bytes.write(v)
    }

    private fun int(v: Int) {
        short(v ushr 16)
        short(v)
    }

    internal fun group(tag: Int) = bytes.write(tag)

    private fun raw(tag: Int, name: String, value: ByteArray) {
        bytes.write(tag)
        val n = name.toByteArray()
        short(n.size)
        bytes.write(n)
        short(value.size)
        bytes.write(value)
    }

    private fun value(tag: Int, name: String, text: String) = raw(tag, name, text.toByteArray())

    fun name(name: String, value: String) = value(0x42, name, value)
    fun mimeType(name: String, value: String) = value(0x49, name, value)
    fun keywords(name: String, vararg values: String) =
        values.forEachIndexed { i, v -> value(0x44, if (i == 0) name else "", v) }

    fun integer(name: String, value: Int) {
        bytes.write(0x21)
        val n = name.toByteArray()
        short(n.size)
        bytes.write(n)
        short(4)
        int(value)
    }

    /** A collection attribute. Inside [members], names are those of the collection's members. */
    fun collection(name: String, members: IppCollection.() -> Unit) {
        raw(0x34, name, ByteArray(0))
        IppCollection().members()
        raw(0x37, "", ByteArray(0))
    }

    inner class IppCollection {
        private fun member(name: String) = raw(0x4a, "", name.toByteArray())

        fun keyword(name: String, value: String) {
            member(name)
            raw(0x44, "", value.toByteArray())
        }

        fun integer(name: String, value: Int) {
            member(name)
            raw(0x21, "", byteArrayOf((value shr 24).toByte(), (value shr 16).toByte(), (value shr 8).toByte(), value.toByte()))
        }

        fun collection(name: String, members: IppCollection.() -> Unit) {
            member(name)
            raw(0x34, "", ByteArray(0))
            members()
            raw(0x37, "", ByteArray(0))
        }
    }

    internal fun finish(): ByteArray {
        group(3)
        return bytes.toByteArray()
    }

    internal companion object {
        const val OPERATION = 1
        const val JOB = 2
    }
}

private class ChunkedOutput(out: OutputStream) : FilterOutputStream(out) {
    private val buffer = ByteArrayOutputStream(SIZE)

    override fun write(b: Int) {
        buffer.write(b)
        if (buffer.size() >= SIZE) send()
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        buffer.write(b, off, len)
        if (buffer.size() >= SIZE) send()
    }

    override fun flush() = Unit

    private fun send() {
        if (buffer.size() == 0) return
        out.ascii("${buffer.size().toString(16)}\r\n")
        buffer.writeTo(out)
        out.ascii("\r\n")
        buffer.reset()
    }

    fun finish() {
        send()
        out.ascii("0\r\n\r\n")
    }

    private companion object {
        const val SIZE = 16384
    }
}
