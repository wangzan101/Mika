package com.wangzan101.mika.peers.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.net.Inet4Address
import java.net.InetAddress

class LanAddressesTest {
    private fun a(iface: String, ip: String) = LanAddresses.Address(iface, InetAddress.getByName(ip) as Inet4Address, 24)

    @Test
    fun `热点地址：取开热点后新出现的地址，不看接口名（小米系热点在 wlan1）`() {
        val sta = a("wlan0", "10.15.79.51")
        val ap = a("wlan1", "192.168.43.1")
        assertEquals(ap, LanAddresses.hotspotAddress(listOf(sta), listOf(sta, ap)))
    }

    @Test
    fun `热点地址：新地址里热点式命名优先，移动数据接口不算`() {
        val before = listOf(a("wlan0", "10.15.79.51"))
        val now = listOf(a("rmnet_data2", "10.60.9.116"), a("wlan2", "192.168.50.1"), a("ap0", "192.168.49.1"))
        assertEquals("ap0", LanAddresses.hotspotAddress(before, now)?.iface)
        assertEquals("wlan2", LanAddresses.hotspotAddress(before, now.dropLast(1))?.iface)
        // 只有移动数据换了地址、Wi-Fi 没变：不是热点
        assertNull(LanAddresses.hotspotAddress(before, listOf(a("wlan0", "10.15.79.51"), a("rmnet_data2", "10.60.9.116"))))
    }

    @Test
    fun `热点地址：没有新地址时退回已有的热点式接口`() {
        val ap = a("swlan0", "192.168.43.1")
        assertEquals(ap, LanAddresses.hotspotAddress(listOf(ap), listOf(ap)))
        assertNull(LanAddresses.hotspotAddress(emptyList(), emptyList()))
    }
}
