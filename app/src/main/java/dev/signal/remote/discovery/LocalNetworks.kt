package dev.signal.remote.discovery

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import java.net.InetAddress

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

internal fun ConnectivityManager.preferredNetwork(networks: Set<Network>, host: String? = null): Network? {
    val destination = host?.let { runCatching { InetAddress.getByName(it) }.getOrNull() }
    fun onLink(network: Network): Boolean = destination != null &&
        getLinkProperties(network)?.routes?.any { it.gateway?.isAnyLocalAddress != false && it.matches(destination) } == true
    val active = activeNetwork
    return networks.firstOrNull { it == active && onLink(it) }
        ?: networks.firstOrNull(::onLink)
        ?: active?.takeIf { it in networks }
        ?: networks.firstOrNull { getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true }
        ?: networks.firstOrNull()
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
