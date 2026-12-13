package dev.signal.remote.protocol

import java.net.InetAddress

private val NumericIpv6 = Regex("[0-9a-fA-F:.]+")
private val NumericIpv4 = Regex("(?:[0-9]{1,3}\\.){3}[0-9]{1,3}")

internal fun numericAddress(address: String): InetAddress? {
    val host = address.trim().removeSurrounding("[", "]").substringBefore('%')
    if (':' in host) {
        if (!host.matches(NumericIpv6)) return null
        return runCatching { InetAddress.getByName(host) }.getOrNull()
    }
    if (!host.matches(NumericIpv4)) return null
    val octets = host.split('.').map(String::toInt)
    if (octets.any { it !in 0..255 }) return null
    return InetAddress.getByAddress(octets.map(Int::toByte).toByteArray())
}

/** Accepts private and link-local IP literals for device discovery and manual entry. */
fun String.isLocalNetworkAddress(): Boolean {
    val parsed = numericAddress(this) ?: return false
    val bytes = parsed.address
    val uniqueLocalIpv6 = bytes.size == 16 && (bytes[0].toInt() and 0xFE) == 0xFC
    return parsed.isSiteLocalAddress || parsed.isLinkLocalAddress || uniqueLocalIpv6
}
