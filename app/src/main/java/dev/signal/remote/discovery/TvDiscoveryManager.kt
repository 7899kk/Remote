package dev.signal.remote.discovery

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import dev.signal.remote.protocol.TvTrust
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import dev.signal.remote.protocol.TvDevice
import dev.signal.remote.protocol.TvPlatform
import dev.signal.remote.protocol.isLocalNetworkAddress
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.callbackFlow
import okio.Buffer
import okhttp3.OkHttpClient
import okhttp3.HttpUrl
import java.net.Inet4Address
import java.net.InetSocketAddress
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.Request
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import android.util.Xml
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.Proxy
import java.net.SocketTimeoutException
import java.net.URI
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

class TvDiscoveryManager(context: Context) {
    private val wifi = context.getSystemService(WifiManager::class.java)
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val nsd = context.getSystemService(NsdManager::class.java)
    private val rest = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).dns(LanDns)
        .connectTimeout(1200, TimeUnit.MILLISECONDS).callTimeout(2300, TimeUnit.MILLISECONDS)
        .followRedirects(false).build()

    fun networks() = connectivity.localNetworkChanges()

    fun scan(): Flow<TvDevice> = channelFlow {
        val network = connectivity.preferredNetwork(connectivity.localNetworks()) ?: return@channelFlow
        val lock = wifi.createMulticastLock("signal:discovery").apply { setReferenceCounted(false) }
        try {
            lock.acquire()
            val mdns = launch {
                try {
                    androidTvs().collect { send(it) }
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    // SSDP can continue if Android's mDNS service is unavailable.
                }
            }
            val localRest = rest.newBuilder().socketFactory(network.socketFactory).build()
            val secureRest = secureProbe(network)
            val ssdp = launch(Dispatchers.IO) {
                try {
                    discoverSsdp(network, localRest, secureRest) { send(it) }
                } catch (error: CancellationException) {
                    throw error
                } catch (_: java.io.IOException) {
                    // Wi-Fi may disappear while a scan is open.
                }
            }
            val unicast = launch(Dispatchers.IO) {
                delay(1_200)
                findByAddress(network, localRest, secureRest) { send(it) }
            }
            delay(15_000)
            mdns.cancel()
            ssdp.cancel()
            unicast.cancel()
        } finally {
            if (lock.isHeld) lock.release()
        }
    }

    @Suppress("DEPRECATION")
    private fun androidTvs(): Flow<TvDevice> = callbackFlow {
        val found = Channel<NsdServiceInfo>(32)
        val resolver = launch {
            for (service in found) {
                val resolved = withTimeoutOrNull(3_000) {
                    suspendCancellableCoroutine<NsdServiceInfo?> { continuation ->
                        try {
                            nsd.resolveService(service, object : NsdManager.ResolveListener {
                                override fun onResolveFailed(info: NsdServiceInfo, code: Int) {
                                    continuation.resume(null)
                                }

                                override fun onServiceResolved(info: NsdServiceInfo) {
                                    continuation.resume(info)
                                }
                            })
                        } catch (_: IllegalArgumentException) {
                            continuation.resume(null)
                        }
                    }
                }
                if (resolved == null) continue
                val addresses = if (Build.VERSION.SDK_INT >= 34) resolved.hostAddresses else listOfNotNull(resolved.host)
                // A link-local IPv6 address carries a zone ("%wlan0") that a URL cannot hold, so
                // prefer a routable IPv4 address and keep IPv6 only when nothing else answers.
                val host = addresses
                    .filterNot { it is java.net.Inet6Address && it.isLinkLocalAddress }
                    .sortedBy { if (it is Inet4Address) 0 else 1 }
                    .firstNotNullOfOrNull { it.hostAddress?.takeIf(String::isLocalNetworkAddress) } ?: continue
                trySend(TvDevice(resolved.serviceName, host, TvPlatform.AndroidTv))
            }
        }
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(type: String) = Unit
            override fun onDiscoveryStopped(type: String) = Unit
            override fun onServiceFound(service: NsdServiceInfo) { found.trySend(service) }
            override fun onServiceLost(service: NsdServiceInfo) = Unit
            override fun onStartDiscoveryFailed(type: String, code: Int) { close() }
            override fun onStopDiscoveryFailed(type: String, code: Int) { close() }
        }
        nsd.discoverServices("_androidtvremote2._tcp.", NsdManager.PROTOCOL_DNS_SD, listener)
        awaitClose {
            found.close()
            resolver.cancel()
            runCatching { nsd.stopServiceDiscovery(listener) }
        }
    }

    private fun secureProbe(network: Network): OkHttpClient {
        val trust = TvTrust("", pinOnFirstUse = false)
        return rest.newBuilder().socketFactory(network.socketFactory)
            .sslSocketFactory(trust.context().socketFactory, trust)
            .hostnameVerifier { _, _ -> true }.build()
    }

    private suspend fun discoverSsdp(
        network: Network,
        http: OkHttpClient,
        secure: OkHttpClient,
        emit: suspend (TvDevice) -> Unit
    ) = coroutineScope {
        val responders = mutableSetOf<String>()
        DatagramSocket().use { socket ->
            network.bindSocket(socket)
            socket.soTimeout = 400
            val group = InetAddress.getByName("239.255.255.250")
            val targets = listOf(
                "urn:dial-multiscreen-org:service:dial:1",
                "urn:samsung.com:device:RemoteControlReceiver:1",
                "urn:samsung.com:device:MainTVServer2:1",
                "urn:schemas-upnp-org:device:MediaRenderer:1",
                "ssdp:all"
            )
            repeat(2) {
                for (target in targets) {
                    val query = (
                        "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\n" +
                        "MAN: \"ssdp:discover\"\r\nMX: 3\r\nST: $target\r\n\r\n"
                    ).encodeToByteArray()
                    socket.send(DatagramPacket(query, query.size, group, 1900))
                }
            }
            val deadline = android.os.SystemClock.elapsedRealtime() + 5_000
            while (android.os.SystemClock.elapsedRealtime() < deadline && responders.size < 32) {
                ensureActive()
                val packet = DatagramPacket(ByteArray(8192), 8192)
                try {
                    socket.receive(packet)
                } catch (_: SocketTimeoutException) {
                    continue
                }
                val address = packet.address.hostAddress?.takeIf(String::isLocalNetworkAddress) ?: continue
                val response = String(packet.data, 0, packet.length, Charsets.UTF_8)
                if (!response.lineSequence().first().matches(Regex("HTTP/1\\.[01] 200(?: .*|)", RegexOption.IGNORE_CASE)) ||
                    !responders.add(address)) continue
                val location = response.lineSequence().firstOrNull { it.startsWith("LOCATION:", true) }
                    ?.substringAfter(':')?.trim()
                launch {
                    val description = location?.let { runCatching { URI(it) }.getOrNull() }
                        ?.takeIf { it.scheme == "http" && it.host == address && it.userInfo == null }
                        ?.let { read(http, it.toString()) }
                        ?.let(::parseDescription)
                    val fireTv = findFireTv(http, secure, address, description)
                    val tv = fireTv ?: identifySamsung(http, address, description, response)
                    if (tv != null) emit(tv)
                }
            }
        }
    }

    private fun identifySamsung(http: OkHttpClient, address: String, info: DeviceDescription?, response: String): TvDevice? {
        samsungApi(http, address, false)?.let { return it }
        if (info?.manufacturer?.contains("samsung", true) == true || response.contains("urn:samsung.com:", true)) {
            return TvDevice(info?.name.orEmpty().ifBlank { "Samsung TV" }, address, TvPlatform.Samsung)
        }
        return null
    }

    private fun findFireTv(
        http: OkHttpClient,
        secure: OkHttpClient,
        address: String,
        info: DeviceDescription? = null
    ): TvDevice? {
        val amazonDescription = info != null && (
            info.model.contains("Fire TV", true) || info.model.startsWith("AFT", true) ||
                info.name.contains("Fire TV", true) || info.manufacturer.contains("amazon", true)
            )
        val dial = probe(
            http,
            HttpUrl.Builder().scheme("http").host(address).port(8009)
                .addPathSegments("apps/FireTVRemote").build().toString()
        )
        // Fire OS answers this path with 200 while the remote receiver runs, with 404/503 when the
        // stick is asleep, and some firmware omits the DIAL description entirely.
        val running = dial != null && (dial.code in 200..299 || dial.text?.contains("FireTVRemote", true) == true)
        if (!amazonDescription && !running && !lightningAlive(secure, address)) return null
        return TvDevice(info?.name.orEmpty().ifBlank { "Fire TV" }, address, TvPlatform.FireTv)
    }

    /** Fire TV's Lightning service on 8080 answers with 401 until it is paired, which identifies the device. */
    private fun lightningAlive(secure: OkHttpClient, address: String): Boolean {
        val reply = probe(
            secure,
            HttpUrl.Builder().scheme("https").host(address).port(8080)
                .addPathSegments("v1/FireTV/status").build().toString()
        ) ?: return false
        return reply.code in setOf(200, 401, 403) || reply.text?.contains("FireTV", true) == true
    }

    private fun samsungApi(http: OkHttpClient, address: String, tls: Boolean): TvDevice? {
        val url = HttpUrl.Builder().scheme(if (tls) "https" else "http").host(address)
            .port(if (tls) 8002 else 8001).addPathSegments("api/v2/").build()
        val api = read(http, url.toString())?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return null
        val device = api.optJSONObject("device")
        val identifiers = listOf(api.optString("type"), device?.optString("manufacturer"), device?.optString("type"))
        if (identifiers.none { it?.contains("samsung", true) == true } &&
            device?.has("TokenAuthSupport") != true && device?.optString("type") != "Samsung SmartTV") return null
        val name = api.optString("name").ifBlank { device?.optString("name").orEmpty() }
        return TvDevice(name.ifBlank { "Samsung TV" }, address, TvPlatform.Samsung)
    }

    private suspend fun findByAddress(
        network: Network,
        http: OkHttpClient,
        secure: OkHttpClient,
        emit: suspend (TvDevice) -> Unit
    ) = coroutineScope {
        val local = connectivity.getLinkProperties(network)?.linkAddresses
            ?.firstOrNull { it.address is Inet4Address && !it.address.isLinkLocalAddress } ?: return@coroutineScope
        val prefix = local.prefixLength.coerceAtLeast(24)
        if (prefix >= 31) return@coroutineScope
        val bytes = local.address.address
        val own = bytes.last().toInt() and 255
        val blockSize = 1 shl (32 - prefix)
        val start = own and (256 - blockSize)
        val permits = Semaphore(32)
        for (last in (start + 1) until (start + blockSize - 1)) {
            if (last == own) continue
            launch {
                permits.withPermit {
                    val address = InetAddress.getByAddress(bytes.copyOf().apply { this[3] = last.toByte() })
                    val ip = address.hostAddress?.takeIf(String::isLocalNetworkAddress) ?: return@withPermit
                    if (hasPort(network, address, 6467) && hasPort(network, address, 6466)) {
                        emit(TvDevice("Android TV", ip, TvPlatform.AndroidTv))
                    }
                    if (hasPort(network, address, 8009)) {
                        val fireTv = findFireTv(http, secure, ip)
                        if (fireTv != null) {
                            emit(fireTv)
                            return@withPermit
                        }
                    }
                    val plain = if (hasPort(network, address, 8001)) samsungApi(http, ip, false) else null
                    val tls = if (plain == null && hasPort(network, address, 8002)) samsungApi(secure, ip, true) else null
                    val samsung = plain ?: tls
                    if (samsung != null) {
                        emit(samsung)
                        return@withPermit
                    }
                    if (!hasPort(network, address, 8080)) return@withPermit
                    val tv = if (lightningAlive(secure, ip)) TvDevice("Fire TV", ip, TvPlatform.FireTv)
                    else findPinTv(network, address, ip, http)
                    if (tv != null) emit(tv)
                }
            }
        }
    }

    private fun findPinTv(network: Network, address: InetAddress, ip: String, http: OkHttpClient): TvDevice? {
        if (!hasPort(network, address, 8000)) return null
        val state = read(http, "http://$ip:8080/ws/apps/CloudPINPage") ?: return null
        if (!state.contains("CloudPINPage", true) || !state.contains("state>", true)) return null
        return TvDevice("Samsung TV", ip, TvPlatform.Samsung)
    }

    private fun hasPort(network: Network, address: InetAddress, port: Int): Boolean = try {
        network.socketFactory.createSocket().use { it.connect(InetSocketAddress(address, port), 300) }
        true
    } catch (_: java.io.IOException) {
        false
    }

    private fun read(http: OkHttpClient, url: String): String? =
        probe(http, url)?.takeIf { it.code in 200..299 }?.text

    /** Reads a status code and a bounded body, so 401/404 answers can still identify a device. */
    private fun probe(http: OkHttpClient, url: String): HttpReply? = runCatching {
        http.newCall(Request.Builder().url(url).build()).execute().use { response ->
            val source = response.body?.source()
            val buffer = Buffer()
            if (source != null) {
                while (buffer.size <= 8_192 && source.read(buffer, 2_048) != -1L) Unit
            }
            HttpReply(response.code, buffer.readUtf8())
        }
    }.getOrNull()

    private data class HttpReply(val code: Int, val text: String?)

    private data class DeviceDescription(val manufacturer: String, val name: String, val model: String)

    private fun parseDescription(xml: String): DeviceDescription? = runCatching {
        val parser = Xml.newPullParser().apply {
            setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
            setInput(xml.reader())
        }
        var manufacturer = ""
        var name = ""
        var model = ""
        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType != XmlPullParser.START_TAG) continue
            when (parser.name) {
                "friendlyName" -> if (name.isEmpty()) name = parser.nextText().trim()
                "manufacturer" -> if (manufacturer.isEmpty()) manufacturer = parser.nextText().trim()
                "modelName" -> if (model.isEmpty()) model = parser.nextText().trim()
            }
        }
        DeviceDescription(manufacturer, name, model)
    }.getOrNull()
}
