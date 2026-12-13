package dev.signal.remote.discovery

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import okhttp3.Dns
import java.net.UnknownHostException
import dev.signal.remote.protocol.isLocalNetworkAddress
import java.net.InetAddress
import java.net.Inet4Address
import java.net.Inet6Address

internal val localNetworkRequest: NetworkRequest
    get() = NetworkRequest.Builder()
        .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
        .build()

@Suppress("DEPRECATION")
internal fun ConnectivityManager.localNetworks(excluded: Network? = null): Set<Network> =
    allNetworks.filterTo(linkedSetOf()) { network ->
        val caps = getNetworkCapabilities(network)
        network != excluded && (caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true ||
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true)
    }

/**
 * Parses an address without touching DNS. TV addresses arrive from discovery, manual entry, and saved
 * pairings as numeric literals; resolving them through the system resolver lets a VPN, Private DNS, or
 * a cellular default network look up a LAN device, which either fails or hangs.
 */
internal fun numericAddress(host: String): InetAddress? {
    val text = host.trim().removeSurrounding("[", "]").substringBefore('%')
    if (text.isEmpty()) return null
    if (':' !in text) {
        if (!text.matches(Regex("(?:[0-9]{1,3}\\.){3}[0-9]{1,3}"))) return null
    } else if (!text.matches(Regex("[0-9A-Fa-f:.]+(?:%[A-Za-z0-9_.-]+)?"))) {
        return null
    }
    return runCatching { InetAddress.getByName(text) }.getOrNull()
        ?.takeIf { it is Inet4Address || it is Inet6Address }
}

/**
 * OkHttp sends every URL host to the system resolver. On phones with Private DNS (DNS over TLS) or a
 * VPN that captures DNS, that lookup can fail or block for seconds even when the TV sits on the same
 * Wi-Fi. This resolver answers numeric TV addresses itself, so the remote never asks DNS at all.
 */
internal object LanDns : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        if (!hostname.isLocalNetworkAddress()) throw UnknownHostException("Expected a local TV address")
        val address = numericAddress(hostname) ?: throw UnknownHostException("Expected a numeric TV address")
        return listOf(address)
    }
}

private fun onSameSubnet(local: InetAddress, remote: InetAddress, prefixLength: Int): Boolean {
    val a = local.address
    val b = remote.address
    if (a.size != b.size || prefixLength !in 1 until a.size * 8) return false
    val whole = prefixLength / 8
    if (!a.copyOfRange(0, whole).contentEquals(b.copyOfRange(0, whole))) return false
    val bits = prefixLength % 8
    if (bits == 0) return true
    val mask = (0xFF shl (8 - bits)) and 0xFF
    return (a[whole].toInt() and 0xFF and mask) == (b[whole].toInt() and 0xFF and mask)
}

internal fun ConnectivityManager.preferredNetwork(networks: Set<Network>, host: String? = null): Network? {
    val destination = host?.let(::numericAddress)
    // A VPN can capture the default route and DNS while the TV stays on plain Wi-Fi.
    val usable = networks.filterNot {
        getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
    }.ifEmpty { networks }
    fun onLink(network: Network): Boolean {
        if (destination == null) return false
        val properties = getLinkProperties(network) ?: return false
        return properties.linkAddresses.any { onSameSubnet(it.address, destination, it.prefixLength) }
    }
    val active = activeNetwork
    return usable.firstOrNull { it == active && onLink(it) }
        ?: usable.firstOrNull(::onLink)
        ?: usable.firstOrNull { network ->
            destination != null && getLinkProperties(network)?.routes?.any {
                !it.isDefaultRoute && it.matches(destination)
            } == true
        }
        ?: active?.takeIf { it in usable }
        ?: usable.firstOrNull { getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true }
        ?: usable.firstOrNull()
}

internal fun ConnectivityManager.localNetworkChanges() = callbackFlow {
    val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onLinkPropertiesChanged(network: Network, properties: android.net.LinkProperties) {
            trySend(preferredNetwork(localNetworks()))
        }
        override fun onLost(network: Network) {
            trySend(preferredNetwork(localNetworks(network)))
        }
    }
    registerNetworkCallback(localNetworkRequest, callback)
    trySend(preferredNetwork(localNetworks()))
    awaitClose { unregisterNetworkCallback(callback) }
}.distinctUntilChanged()
