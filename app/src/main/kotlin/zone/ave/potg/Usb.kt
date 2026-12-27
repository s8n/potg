// SPDX-License-Identifier: GPL-3.0-or-later
package zone.ave.potg

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.hardware.usb.UsbRequest
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import zone.ave.potg.core.DeviceId
import zone.ave.potg.core.Driver
import zone.ave.potg.core.Drivers
import zone.ave.potg.core.PrintCancelled

/** What is known about an attached printer. [deviceId] is null until the printer has been asked for it. */
data class UsbPrinter(
    val device: UsbDevice,
    val name: String,
    val permitted: Boolean,
    val deviceId: DeviceId?,
    val hasRaw: Boolean,
    val hasIpp: Boolean,
    val chosenDriver: Driver?,
) {
    /** Stays the same when the printer is plugged in again, unlike [UsbDevice.getDeviceName]. */
    val key get() = UsbPrinters.key(device)
    val candidates get() = Drivers.candidates(deviceId, hasRaw, hasIpp)
    val driver get() = chosenDriver ?: candidates.firstOrNull()

    /** Drivers the user may force, whether or not the printer claims to understand them. */
    val possible
        get() = Driver.entries.filter { if (it == Driver.IPP) hasIpp else hasRaw }
}

private class Port(val iface: UsbInterface, val out: UsbEndpoint, val input: UsbEndpoint?) {
    val ipp get() = iface.interfaceProtocol == 4
}

object UsbPrinters {
    private const val ACTION_PERMISSION = "zone.ave.potg.USB_PERMISSION"

    fun key(device: UsbDevice) = "%04x:%04x".format(device.vendorId, device.productId)

    private fun manager(context: Context) = context.getSystemService(UsbManager::class.java)
    private fun prefs(context: Context) = context.getSharedPreferences("printers", Context.MODE_PRIVATE)

    fun list(context: Context): List<UsbPrinter> {
        val usb = manager(context) ?: return emptyList()
        return usb.deviceList.values.sortedBy { it.deviceName }.mapNotNull { describe(context, usb, it) }
    }

    fun find(context: Context, key: String) = list(context).firstOrNull { it.key == key }

    private fun describe(context: Context, usb: UsbManager, device: UsbDevice): UsbPrinter? {
        val ports = ports(device)
        if (ports.isEmpty()) return null
        val key = key(device)
        val id = prefs(context).getString("id/$key", null)?.let(DeviceId::parse)
        val model = id?.model ?: device.productName ?: "USB printer $key"
        val make = id?.make ?: device.manufacturerName
        val name = if (make == null || model.startsWith(make, ignoreCase = true)) model else "$make $model"
        return UsbPrinter(
            device, name, usb.hasPermission(device), id,
            hasRaw = ports.any { !it.ipp },
            hasIpp = ports.any { it.ipp },
            chosenDriver = prefs(context).getString("driver/$key", null)?.let { name ->
                Driver.entries.firstOrNull { it.name == name }
            },
        )
    }

    fun setDriver(context: Context, key: String, driver: Driver?) = prefs(context).edit {
        if (driver == null) remove("driver/$key") else putString("driver/$key", driver.name)
    }

    /** Every alternate setting is a separate [UsbInterface] here. */
    private fun ports(device: UsbDevice): List<Port> = (0 until device.interfaceCount).mapNotNull { i ->
        val iface = device.getInterface(i)
        if (iface.interfaceClass != UsbConstants.USB_CLASS_PRINTER) return@mapNotNull null
        val bulk = (0 until iface.endpointCount).map(iface::getEndpoint).filter { it.type == UsbConstants.USB_ENDPOINT_XFER_BULK }
        val out = bulk.firstOrNull { it.direction == UsbConstants.USB_DIR_OUT } ?: return@mapNotNull null
        val input = bulk.firstOrNull { it.direction == UsbConstants.USB_DIR_IN }
        when (iface.interfaceProtocol) {
            0, 1, 2 -> Port(iface, out, input)
            4 -> if (input != null) Port(iface, out, input) else null
            else -> null
        }
    }

    /** Asks the user for access if needed. Blocks, so not for the main thread. */
    fun ensurePermission(context: Context, device: UsbDevice, cancelled: () -> Boolean = { false }): Boolean {
        val usb = manager(context)
        if (usb.hasPermission(device)) return true
        val answered = CountDownLatch(1)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = answered.countDown()
        }
        val app = context.applicationContext
        ContextCompat.registerReceiver(app, receiver, IntentFilter(ACTION_PERMISSION), ContextCompat.RECEIVER_NOT_EXPORTED)
        try {
            val intent = Intent(ACTION_PERMISSION).setPackage(app.packageName)
            // The system adds the answer to the intent, so it has to be mutable.
            val flags = if (android.os.Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            usb.requestPermission(device, PendingIntent.getBroadcast(app, 0, intent, flags))
            for (i in 0 until 240) {
                if (answered.await(500, TimeUnit.MILLISECONDS) || usb.hasPermission(device) || cancelled()) break
            }
        } finally {
            app.unregisterReceiver(receiver)
        }
        return usb.hasPermission(device)
    }

    /** Asks the printer for its device ID and remembers it. Needs permission; blocks. */
    fun identify(context: Context, device: UsbDevice): UsbPrinter? {
        val usb = manager(context)
        synchronized(UsbPrinters) {
            val connection = usb.openDevice(device) ?: throw IOException("Cannot open the printer")
            try {
                val ids = ports(device).mapNotNull { readDeviceId(connection, it) }
                val best = ids.firstOrNull { !isFax(it) } ?: ids.firstOrNull()
                if (best != null) prefs(context).edit { putString("id/${key(device)}", best) }
            } finally {
                connection.close()
            }
        }
        return describe(context, usb, device)
    }

    private fun isFax(id: String) = DeviceId.parse(id).model.orEmpty().contains("fax", ignoreCase = true)

    private fun readDeviceId(connection: UsbDeviceConnection, port: Port): String? {
        if (!connection.claimInterface(port.iface, true)) return null
        try {
            val reply = ByteArray(1024)
            // GET_DEVICE_ID from the USB printer class
            val index = (port.iface.id shl 8) or port.iface.alternateSetting
            val size = connection.controlTransfer(0xA1, 0, 0, index, reply, reply.size, 3000)
            return DeviceId.textFromReply(reply, size)
        } finally {
            connection.releaseInterface(port.iface)
        }
    }

    fun connect(
        context: Context,
        device: UsbDevice,
        ipp: Boolean,
        cancelled: () -> Boolean,
        onStall: (String?) -> Unit,
    ): UsbPrinterConnection = synchronized(UsbPrinters) {
        val usb = manager(context)
        val connection = usb.openDevice(device) ?: throw IOException("Cannot open the printer")
        try {
            val matching = ports(device).filter { it.ipp == ipp }
            // A multifunction device may offer its fax as a second printer.
            val port = (if (matching.size > 1) matching.firstOrNull { p -> readDeviceId(connection, p)?.let { !isFax(it) } == true } else null)
                ?: matching.firstOrNull()
                ?: throw IOException("The printer has no ${if (ipp) "IPP over USB" else "raw printing"} interface")
            if (!connection.claimInterface(port.iface, true)) throw IOException("The printer is in use by another app")
            if (port.iface.alternateSetting > 0 && !connection.setInterface(port.iface)) {
                throw IOException("Cannot select the printer's interface")
            }
            UsbPrinterConnection(connection, port.iface, port.out, port.input, cancelled, onStall)
        } catch (e: Throwable) {
            connection.close()
            throw e
        }
    }
}

/**
 * An open printer interface, for use by one thread.
 *
 * Transfers go through [UsbRequest] rather than bulkTransfer(), because a bulkTransfer() that times out
 * does not say how much was sent. A request can simply be waited on for longer, which is what has to
 * happen when the printer stops taking data because it is out of paper.
 */
class UsbPrinterConnection internal constructor(
    private val connection: UsbDeviceConnection,
    private val iface: UsbInterface,
    private val outEndpoint: UsbEndpoint,
    private val inEndpoint: UsbEndpoint?,
    private val cancelled: () -> Boolean,
    private val onStall: (String?) -> Unit,
) : AutoCloseable {
    /** The printer's own idea of what is wrong, or null. Not every printer reports this. */
    fun problem(): String? {
        val status = ByteArray(1)
        val index = iface.id
        if (connection.controlTransfer(0xA1, 1, 0, index, status, 1, 1000) != 1) return null
        val bits = status[0].toInt()
        return when {
            bits and 0x20 != 0 -> "Out of paper"
            bits and 0x08 == 0 -> "The printer reports an error"
            else -> null
        }
    }

    val output: OutputStream = object : OutputStream() {
        private val buffer = ByteBuffer.allocateDirect(16384)
        private var endsOnFullPacket = false

        override fun write(b: Int) {
            buffer.put(b.toByte())
            if (!buffer.hasRemaining()) send()
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            var done = 0
            while (done < len) {
                val n = minOf(len - done, buffer.remaining())
                buffer.put(b, off + done, n)
                done += n
                if (!buffer.hasRemaining()) send()
            }
        }

        private fun send() {
            buffer.flip()
            if (!buffer.hasRemaining()) {
                buffer.clear()
                return
            }
            endsOnFullPacket = buffer.remaining() % outEndpoint.maxPacketSize == 0
            while (buffer.hasRemaining()) {
                if (transfer(outEndpoint, buffer, null) == 0) throw IOException("Lost the connection to the printer")
            }
            buffer.clear()
        }

        override fun flush() {
            send()
            // An empty packet marks the end of data that filled its last packet exactly.
            if (endsOnFullPacket) transfer(outEndpoint, ByteBuffer.allocateDirect(0), null)
            endsOnFullPacket = false
        }
    }

    val input: InputStream = object : InputStream() {
        private val buffer = ByteBuffer.allocateDirect(16384).apply { limit(0) }

        override fun read(): Int {
            if (!fill()) return -1
            return buffer.get().toInt() and 255
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (!fill()) return -1
            return minOf(len, buffer.remaining()).also { buffer.get(b, off, it) }
        }

        private fun fill(): Boolean {
            if (buffer.hasRemaining()) return true
            val endpoint = inEndpoint ?: return false
            // Empty packets are legal between replies, but not without end.
            repeat(100) {
                buffer.clear()
                transfer(endpoint, buffer, REPLY_TIMEOUT)
                buffer.flip()
                if (buffer.hasRemaining()) return true
                Thread.sleep(10)
            }
            return false
        }
    }

    private fun transfer(endpoint: UsbEndpoint, buffer: ByteBuffer, timeout: Long?): Int {
        val start = buffer.position()
        val request = UsbRequest()
        if (!request.initialize(connection, endpoint)) throw IOException("USB error while preparing a transfer")
        try {
            if (!request.queue(buffer)) throw IOException("Lost the connection to the printer")
            val began = System.nanoTime()
            var stalled = false
            while (true) {
                try {
                    if (connection.requestWait(WAIT) === request) break
                    throw IOException("Lost the connection to the printer")
                } catch (_: TimeoutException) {
                    val waited = (System.nanoTime() - began) / 1_000_000
                    val giveUp = timeout != null && waited > timeout
                    if (giveUp || (cancelled() && waited > CANCEL_GRACE)) {
                        request.cancel()
                        runCatching { connection.requestWait(WAIT) }
                        throw if (giveUp) IOException("The printer does not answer") else PrintCancelled()
                    }
                    if (timeout == null && waited > STALL) {
                        stalled = true
                        onStall(problem() ?: "The printer is not taking data. Is it out of paper?")
                    }
                }
            }
            if (stalled) onStall(null)
        } finally {
            request.close()
        }
        return buffer.position() - start
    }

    override fun close() {
        connection.releaseInterface(iface)
        connection.close()
    }

    private companion object {
        const val WAIT = 500L
        const val CANCEL_GRACE = 3_000L
        const val STALL = 5_000L
        const val REPLY_TIMEOUT = 30_000L
    }
}
