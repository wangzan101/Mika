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

    /**
     * 开热点后本机在热点上的地址：开之前记一份 [before]，开好后取新出现的地址——热点接口各家命名不同
     * （ap0、swlan0，小米系是 wlan1），不能只看名字。新地址里热点式命名优先、其次 wlan*；移动数据等其它接口
     * 即使刚换了地址也不算。都没有时退回已有的热点式接口（热点开之前就在的情况）。
     */
    fun hotspotAddress(before: List<Address>, now: List<Address>): Address? {
        val fresh = now.filter { it !in before && rank(it.iface) <= 1 }
        return fresh.firstOrNull { rank(it.iface) == 1 } ?: fresh.firstOrNull() ?: now.firstOrNull { rank(it.iface) == 1 }
    }

    fun rank(iface: String): Int = when {
        iface.startsWith("wlan") -> 0
        iface.startsWith("ap") || iface.startsWith("swlan") || iface.startsWith("softap") -> 1
        else -> 2
    }
}
