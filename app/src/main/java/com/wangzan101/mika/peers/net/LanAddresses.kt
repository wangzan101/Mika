package com.wangzan101.mika.peers.net

import com.wangzan101.mika.core.remote.RemoteAccess
import com.wangzan101.mika.peer.pairing.LanEndpoint
import com.wangzan101.mika.peer.pairing.parseIpv4
import java.net.Inet4Address
import java.net.NetworkInterface

/** 本机的局域网地址：启用、非回环接口上的私有 IPv4，Wi-Fi（wlan*）优先，热点接口（ap*、swlan*、softap*）其次。 */
object LanAddresses {
    data class Address(val iface: String, val ip: Inet4Address, val prefix: Int) {
        fun endpoint(port: Int): LanEndpoint = LanEndpoint(parseIpv4(ip.hostAddress!!)!!, prefix, port)
    }

    fun current(): List<Address> = runCatching {
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            .filter { runCatching { it.isUp && !it.isLoopback }.getOrDefault(false) }
            .flatMap { iface ->
                iface.interfaceAddresses.mapNotNull { a ->
                    val ip = a.address as? Inet4Address ?: return@mapNotNull null
                    if (ip.isLoopbackAddress || !RemoteAccess.privateAddress(ip)) return@mapNotNull null
                    Address(iface.name, ip, a.networkPrefixLength.toInt().coerceIn(0, 32))
                }
            }
            .sortedBy { rank(it.iface) }
    }.getOrDefault(emptyList())

    /** 引导包里最多带 3 个。 */
    fun endpoints(port: Int, limit: Int = 3): List<LanEndpoint> = current().take(limit).map { it.endpoint(port) }

    internal fun rank(iface: String): Int = when {
        iface.startsWith("wlan") -> 0
        iface.startsWith("ap") || iface.startsWith("swlan") || iface.startsWith("softap") -> 1
        else -> 2
    }
}
