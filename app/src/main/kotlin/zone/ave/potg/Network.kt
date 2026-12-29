// SPDX-License-Identifier: GPL-3.0-or-later
package zone.ave.potg

import android.annotation.SuppressLint
import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log
import androidx.core.content.edit
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager
import kotlin.concurrent.thread
import org.json.JSONArray
import org.json.JSONObject
import zone.ave.potg.core.DeviceId
import zone.ave.potg.core.IppClient
import zone.ave.potg.core.NetworkConnection

data class Endpoint(val host: String, val port: Int, val path: String = "") {
    fun toJson(): JSONObject = JSONObject().put("host", host).put("port", port).put("path", path)

    /** For URLs and the Host header, where IPv6 addresses go in brackets. */
    val authority get() = if (':' in host) "[${host.substringBefore('%')}]:$port" else "$host:$port"

    companion object {
        fun fromJson(json: JSONObject?) = json?.let { Endpoint(it.getString("host"), it.getInt("port"), it.getString("path")) }
    }
}

/** A printer on the network. [service] is its mDNS name if it was found that way, and [address] is what the user typed if not. */
data class NetworkPrinter(
    val name: String,
    val service: String?,
    val address: String? = null,
    val ipp: Endpoint? = null,
    val ipps: Endpoint? = null,
    val raw: Endpoint? = null,
    /** In the form of an IEEE 1284 device ID, put together from what the printer announces. */
    val id: String = "",
) {
    val key get() = if (service != null) "net/$service" else "net-address/$address"
    val endpoints get() = listOfNotNull(ipps, ipp, raw)

    fun toJson(): JSONObject = JSONObject().put("name", name).put("service", service).put("address", address).put("id", id)
        .put("ipp", ipp?.toJson()).put("ipps", ipps?.toJson()).put("raw", raw?.toJson())

    fun merge(other: NetworkPrinter) = copy(
        ipp = other.ipp ?: ipp, ipps = other.ipps ?: ipps, raw = other.raw ?: raw,
        id = if (other.id.length > id.length) other.id else id,
    )

    companion object {
        fun fromJson(json: JSONObject) = NetworkPrinter(
            json.getString("name"), json.optString("service").ifEmpty { null }, json.optString("address").ifEmpty { null },
            Endpoint.fromJson(json.optJSONObject("ipp")), Endpoint.fromJson(json.optJSONObject("ipps")),
            Endpoint.fromJson(json.optJSONObject("raw")), json.optString("id"),
        )
    }
}

object NetworkPrinters {
    @Synchronized
    fun saved(context: Context): List<NetworkPrinter> {
        val array = JSONArray(Printers.prefs(context).getString("network", "[]"))
        return List(array.length()) { NetworkPrinter.fromJson(array.getJSONObject(it)) }
    }

    @Synchronized
    fun save(context: Context, printer: NetworkPrinter) =
        store(context, saved(context).filter { it.key != printer.key } + printer)

    /**
     * Printers announce each way to reach them separately, so one may be saved before all are known. Adds the
     * rest, which matters most for encryption. Returns whether there was anything to add.
     */
    @Synchronized
    fun complete(context: Context, found: List<NetworkPrinter>): Boolean {
        val before = saved(context)
        val after = before.map { printer ->
            val fresh = found.firstOrNull { it.key == printer.key } ?: return@map printer
            val hosts = printer.endpoints.map { it.host }
            // Another host would be a printer that has moved, which refresh() takes care of.
            if (fresh.endpoints.any { it.host !in hosts }) return@map printer
            printer.copy(ipp = printer.ipp ?: fresh.ipp, ipps = printer.ipps ?: fresh.ipps, raw = printer.raw ?: fresh.raw)
        }
        if (after == before) return false
        store(context, after)
        return true
    }

    @Synchronized
    fun forget(context: Context, key: String) {
        store(context, saved(context).filter { it.key != key })
        Printers.prefs(context).edit { remove("cert/$key").remove("driver/$key").remove("lightness/$key") }
    }

    private fun store(context: Context, printers: List<NetworkPrinter>) = Printers.prefs(context).edit {
        putString("network", JSONArray(printers.map { it.toJson() }).toString())
    }

    fun describe(context: Context, printer: NetworkPrinter): Printer {
        val id = printer.id.ifEmpty { null }?.let(DeviceId::parse)
        val hasRaw = printer.raw != null
        val hasIpp = printer.ipp != null || printer.ipps != null
        val chosen = Printers.chosenDriver(context, printer.key)
        val candidates = Catalog.drivers(context).candidates(id, hasRaw, hasIpp)
        return Printer(
            printer.key, printer.name.ifBlank { printer.endpoints.firstOrNull()?.host ?: "Network printer" }, Link.Network(printer), true, id, hasRaw, hasIpp,
            chosen, candidates, Printers.lightness(context, printer.key, chosen ?: candidates.firstOrNull()), Catalog.drivers(context).makesDots(chosen ?: candidates.firstOrNull()),
            Catalog.drivers(context).hasColor(chosen ?: candidates.firstOrNull(), id?.urf),
        )
    }

    /**
     * Makes a printer from what the user typed: an address, optionally with a port, or an ipp://, ipps://
     * or socket:// address. Contacts the printer to see what is there. Blocks.
     */
    fun fromAddress(context: Context, text: String): NetworkPrinter {
        val match = Regex("""(?:(\w+)://)?(\[[0-9a-fA-F:.%\w]+]|[^/:\s\[\]]+)(?::(\d{1,5}))?(/\S*)?""").matchEntire(text.trim())
            ?: throw IOException("This is not a valid address")
        val (scheme, bracketed, portText, path) = match.destructured
        val host = bracketed.removeSurrounding("[", "]")
        val port = portText.toIntOrNull()
        if (port != null && port !in 1..65535) throw IOException("This is not a valid address")
        val ippPath = path.ifEmpty { "/ipp/print" }
        val asked = NetworkPrinter(text.trim(), null, text.trim())
        val wanted = when (scheme.lowercase()) {
            "ipp", "http" -> asked.copy(ipp = Endpoint(host, port ?: 631, ippPath))
            "ipps", "https" -> asked.copy(ipps = Endpoint(host, port ?: 631, ippPath))
            "socket" -> asked.copy(raw = Endpoint(host, port ?: 9100))
            "" -> when (port) {
                null -> asked.copy(ipp = Endpoint(host, 631, ippPath), raw = Endpoint(host, 9100))
                9100 -> asked.copy(raw = Endpoint(host, port))
                else -> asked.copy(ipp = Endpoint(host, port, ippPath))
            }
            else -> throw IOException("PrintOnTheGo does not know $scheme://")
        }

        var result = wanted
        var problem: IOException? = null
        if (wanted.ipp != null || wanted.ipps != null) {
            try {
                openIpp(context, wanted, { false }, {}).use { session ->
                    val reply = session.client.request(IppClient.GET_PRINTER_ATTRIBUTES)
                    val model = reply.string("printer-make-and-model")
                    val id = reply.string("printer-device-id") ?: model?.let { "MDL:$it;" }.orEmpty()
                    result = result.copy(name = reply.string("printer-info")?.ifBlank { null } ?: model?.ifBlank { null } ?: wanted.name, id = id)
                }
            } catch (e: IOException) {
                problem = e
                result = result.copy(ipp = null, ipps = null)
            }
        }
        if (wanted.raw != null) {
            try {
                open(wanted.raw).close()
            } catch (e: IOException) {
                problem = problem ?: e
                result = result.copy(raw = null)
            }
        }
        if (result.endpoints.isEmpty()) throw IOException("No printer answers at this address (${problem?.message})", problem)
        return result
    }

    /** An [IppClient] with the connection it uses at the moment. */
    class IppSession(first: Socket, endpoint: Endpoint, scheme: String, connect: (Socket) -> NetworkConnection, again: () -> Socket) :
        AutoCloseable {
        private var connection = connect(first)
        val client = IppClient(connection.input, connection.output, endpoint.authority, endpoint.path, scheme) {
            // Some printers only take one connection at a time.
            connection.close()
            connection = connect(again())
            connection.input to connection.output
        }

        override fun close() = connection.close()
    }

    fun openIpp(context: Context, printer: NetworkPrinter, cancelled: () -> Boolean, onStall: (String?) -> Unit): IppSession {
        val pin = "cert/${printer.key}"
        val prefs = Printers.prefs(context)
        fun session(endpoint: Endpoint, scheme: String, open: () -> Socket) =
            IppSession(open(), endpoint, scheme, { NetworkConnection(it, cancelled, onStall) }, open)
        printer.ipps?.let { endpoint ->
            val known = prefs.getString(pin, null)
            try {
                return session(endpoint, "ipps") {
                    val expected = prefs.getString(pin, null)
                    val (socket, certificate) = openTls(endpoint)
                    if (expected != null && expected != certificate) {
                        socket.close()
                        throw IOException("The printer's certificate has changed. If you expected that, forget the printer and add it again.")
                    }
                    if (expected == null) prefs.edit { putString(pin, certificate) }
                    socket
                }
            } catch (e: SSLException) {
                // Old printers offer encryption that Android rightly refuses. Never fall back once it has worked.
                if (known != null || printer.ipp == null) throw IOException("Cannot connect securely: ${e.message}", e)
            }
        }
        val endpoint = printer.ipp ?: throw IOException("The printer does not support IPP")
        return session(endpoint, "ipp") { open(endpoint) }
    }

    fun openRaw(printer: NetworkPrinter, cancelled: () -> Boolean, onStall: (String?) -> Unit): NetworkConnection =
        NetworkConnection(open(printer.raw ?: throw IOException("The printer does not support raw printing")), cancelled, onStall)

    /**
     * Printers sign their own certificates, so there is nobody to vouch for them. As with SSH, the certificate
     * seen first is remembered, and [openIpp] refuses any other.
     */
    private fun openTls(endpoint: Endpoint): Pair<Socket, String> {
        val plain = open(endpoint)
        try {
            @SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
            val accept = object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = Unit
                override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) = Unit
                override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
            }
            val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf(accept), null) }
                .socketFactory.createSocket(plain, endpoint.host, endpoint.port, true) as SSLSocket
            tls.soTimeout = 15_000
            tls.startHandshake()
            val digest = MessageDigest.getInstance("SHA-256").digest(tls.session.peerCertificates[0].encoded)
            return tls to digest.joinToString("") { "%02x".format(it) }
        } catch (e: Throwable) {
            plain.close()
            throw e
        }
    }

    private fun open(endpoint: Endpoint): Socket {
        val address = InetAddress.getAllByName(endpoint.host).firstOrNull(::isLocal)
            ?: throw IOException("PrintOnTheGo only prints to printers on your own network")
        return Socket().apply {
            try {
                connect(InetSocketAddress(address, endpoint.port), 8000)
            } catch (e: IOException) {
                close()
                throw e
            }
        }
    }

    /** Private, link-local and VPN addresses. */
    private fun isLocal(address: InetAddress): Boolean {
        if (address.isSiteLocalAddress || address.isLinkLocalAddress || address.isLoopbackAddress) return true
        val bytes = address.address.map { it.toInt() and 255 }
        return when (address) {
            is Inet4Address -> bytes[0] == 100 && bytes[1] in 64..127 // shared addresses, as used by Tailscale
            is Inet6Address -> bytes[0] and 0xfe == 0xfc // unique local addresses
            else -> false
        }
    }

    /** Looks a saved printer up again, in case its address has changed. Blocks for a few seconds. */
    fun refresh(context: Context, printer: NetworkPrinter): NetworkPrinter {
        val service = printer.service ?: return printer
        val found = CountDownLatch(1)
        var result = printer
        val discovery = NetworkDiscovery(context) { printers ->
            printers.firstOrNull { it.service == service }?.let { fresh ->
                result = printer.merge(fresh)
                val complete = (printer.ipp == null || fresh.ipp != null) && (printer.ipps == null || fresh.ipps != null) &&
                    (printer.raw == null || fresh.raw != null)
                if (complete) found.countDown()
            }
        }
        discovery.start()
        found.await(6, TimeUnit.SECONDS)
        discovery.stop()
        if (result != printer) save(context, result)
        return result
    }
}

/** Finds printers that announce themselves with mDNS (Bonjour). [onChange] gets the full list each time. */
class NetworkDiscovery(context: Context, private val onChange: (List<NetworkPrinter>) -> Unit) {
    private val nsd = context.getSystemService(NsdManager::class.java)
    private val listeners = mutableListOf<NsdManager.DiscoveryListener>()
    private val found = LinkedHashMap<String, NetworkPrinter>()
    private val queue = ArrayDeque<NsdServiceInfo>()
    private var resolving = false
    private var stopped = false

    @Synchronized
    fun start() {
        for (type in listOf("_ipp._tcp", "_ipps._tcp", "_pdl-datastream._tcp")) {
            val listener = Listener()
            listeners += listener
            runCatching { nsd?.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener) }
                .onFailure { Log.w("potg", "Cannot search the network", it) }
        }
    }

    @Synchronized
    fun stop() {
        stopped = true
        listeners.forEach { runCatching { nsd?.stopServiceDiscovery(it) } }
        listeners.clear()
        queue.clear()
    }

    private inner class Listener : NsdManager.DiscoveryListener {
        override fun onDiscoveryStarted(type: String) = Unit
        override fun onDiscoveryStopped(type: String) = Unit
        override fun onStartDiscoveryFailed(type: String, error: Int) {
            Log.w("potg", "Cannot search the network for $type: $error")
        }

        override fun onStopDiscoveryFailed(type: String, error: Int) = Unit
        override fun onServiceLost(info: NsdServiceInfo) = Unit
        override fun onServiceFound(info: NsdServiceInfo) = synchronized(this@NetworkDiscovery) {
            queue += info
            resolveNext()
        }
    }

    /** Older versions of Android can only resolve one service at a time. */
    @Suppress("DEPRECATION")
    @Synchronized
    private fun resolveNext() {
        if (resolving || stopped) return
        val next = queue.removeFirstOrNull() ?: return
        resolving = true
        nsd?.resolveService(next, object : NsdManager.ResolveListener {
            override fun onResolveFailed(info: NsdServiceInfo, error: Int) = finished(null)
            override fun onServiceResolved(info: NsdServiceInfo) = finished(info)
        })
    }

    private fun finished(info: NsdServiceInfo?) {
        val list = synchronized(this) {
            resolving = false
            val changed = info != null && add(info)
            resolveNext()
            if (changed && !stopped) found.values.toList() else null
        }
        list?.let(onChange)
    }

    @Suppress("DEPRECATION")
    private fun add(info: NsdServiceInfo): Boolean {
        val host = info.host?.hostAddress ?: return false
        val text = info.attributes.entries.associate { (k, v) -> k.lowercase() to v?.decodeToString().orEmpty() }
        val path = "/" + text["rp"].orEmpty().ifEmpty { "ipp/print" }.removePrefix("/")
        // Port 0 announces that a protocol exists elsewhere but is not offered here.
        if (info.port == 0) return false
        val base = NetworkPrinter(info.serviceName, info.serviceName, id = deviceId(text))
        val type = info.serviceType
        val printer = when {
            "_ipps." in type -> base.copy(ipps = Endpoint(host, info.port, path))
            "_ipp." in type -> base.copy(ipp = Endpoint(host, info.port, path))
            "_pdl-datastream." in type -> base.copy(raw = Endpoint(host, info.port))
            else -> return false
        }
        found[info.serviceName] = found[info.serviceName]?.merge(printer) ?: printer
        return true
    }

    private fun deviceId(text: Map<String, String>): String {
        val formats = text["pdl"].orEmpty().lowercase()
        val commands = text["usb_cmd"].orEmpty().ifEmpty {
            listOfNotNull(
                "PCL".takeIf { "vnd.hp-pcl," in "$formats," },
                "POSTSCRIPT".takeIf { "postscript" in formats },
                "URF".takeIf { "image/urf" in formats },
            ).joinToString(",")
        }
        val model = text["usb_mdl"].orEmpty().ifEmpty { text["ty"].orEmpty() }.ifEmpty { text["product"].orEmpty().trim('(', ')') }
        return listOf("MFG" to text["usb_mfg"], "MDL" to model, "CMD" to commands, "URF" to text["urf"])
            .filter { !it.second.isNullOrEmpty() }.joinToString("") { (k, v) -> "$k:${v!!.replace(';', ' ')};" }
    }
}
