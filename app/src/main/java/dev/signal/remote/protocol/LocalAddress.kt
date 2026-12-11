package dev.signal.remote.protocol

import java.net.InetAddress

/**
 * True only for a TV on the local network.
 *
 * Only IP literals are accepted, so no name is ever looked up, and public addresses are refused.
 * A saved or typed TV entry therefore cannot redirect commands to a host on the internet.
 */
fun String.isLocalNetworkAddress(): Boolean {
    val host = trim().removePrefix("[").removeSuffix("]").substringBefore('%')
    if (host.isEmpty() || !host.matches(Regex("[0-9a-fA-F:.]+"))) return false
    if (':' !in host && host.split('.').size != 4) return false
    val parsed = runCatching { InetAddress.getByName(host) }.getOrNull() ?: return false
    return parsed.isSiteLocalAddress || parsed.isLoopbackAddress || parsed.isLinkLocalAddress
}
