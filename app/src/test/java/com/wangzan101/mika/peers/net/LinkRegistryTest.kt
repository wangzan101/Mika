package com.wangzan101.mika.peers.net

import com.wangzan101.mika.peer.identity.Identity
import com.wangzan101.mika.peer.identity.IdentityId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

class LinkRegistryTest {
    private class FakeLink(override val peerId: IdentityId, override val initiatedByMe: Boolean, val name: String) : RegisteredLink {
        var closedWith: CloseReason? = null
        override fun close(reason: CloseReason) {
            closedWith = reason
        }
        override fun toString() = name
    }

    private val a = Identity.generate().id
    private val b = Identity.generate().id

    @Test
    fun `两边同时拨号：两端保留的是同一条物理连接`() {
        // 连接 X 由 a 发起，连接 Y 由 b 发起。a 这边：X 是我发起的、Y 是对方发起的；b 这边相反。
        val atA = LinkRegistry<FakeLink>(a)
        val atB = LinkRegistry<FakeLink>(b)
        val xAtA = FakeLink(b, initiatedByMe = true, name = "X")
        val yAtA = FakeLink(b, initiatedByMe = false, name = "Y")
        val xAtB = FakeLink(a, initiatedByMe = false, name = "X")
        val yAtB = FakeLink(a, initiatedByMe = true, name = "Y")

        atA.register(xAtA); atA.register(yAtA)
        atB.register(yAtB); atB.register(xAtB)   // 到达顺序不同也一样

        val keptAtA = atA.get(b)!!.name
        val keptAtB = atB.get(a)!!.name
        assertEquals(keptAtA, keptAtB)
        val expected = if (a.value < b.value) "X" else "Y"
        assertEquals(expected, keptAtA)
        val loserAtA = if (expected == "X") yAtA else xAtA
        assertEquals(CloseReason.Duplicate, loserAtA.closedWith)
    }

    @Test
    fun `同一发起方重连：新的替换旧的`() {
        val reg = LinkRegistry<FakeLink>(a)
        val old = FakeLink(b, initiatedByMe = true, name = "old")
        val new = FakeLink(b, initiatedByMe = true, name = "new")
        assertTrue(reg.register(old))
        assertTrue(reg.register(new))
        assertSame(new, reg.get(b))
        assertEquals(CloseReason.Duplicate, old.closedWith)
        assertNull(new.closedWith)
    }

    @Test
    fun `在线集合跟着登记与关闭变化，旧链路的关闭不影响新的`() {
        val reg = LinkRegistry<FakeLink>(a)
        val old = FakeLink(b, initiatedByMe = true, name = "old")
        val new = FakeLink(b, initiatedByMe = true, name = "new")
        reg.register(old)
        assertEquals(setOf(b), reg.online.value)
        reg.register(new)
        reg.onClosed(old)
        assertEquals(setOf(b), reg.online.value)
        reg.onClosed(new)
        assertTrue(reg.online.value.isEmpty())
    }

    @Test
    fun `关闭全部`() {
        val reg = LinkRegistry<FakeLink>(a)
        val l = FakeLink(b, initiatedByMe = false, name = "l")
        reg.register(l)
        reg.closeAll(CloseReason.Local)
        assertEquals(CloseReason.Local, l.closedWith)
    }

    @Test
    fun `握手失败冷却：连续 5 次后冷却，到期解除，成功清零`() {
        var now = 0L
        val cooldown = FailureCooldown(clock = { now })
        val host = InetAddress.getByAddress(byteArrayOf(192.toByte(), 168.toByte(), 1, 9))
        repeat(4) { cooldown.failed(host) }
        assertFalse(cooldown.blocked(host))
        cooldown.failed(host)
        assertTrue(cooldown.blocked(host))
        now = 60_001
        assertFalse(cooldown.blocked(host))
        repeat(4) { cooldown.failed(host) }
        cooldown.succeeded(host)
        cooldown.failed(host)
        assertFalse(cooldown.blocked(host))
    }

    @Test
    fun `网卡排序：Wi-Fi 优先，热点其次`() {
        assertTrue(LanAddresses.rank("wlan0") < LanAddresses.rank("ap0"))
        assertTrue(LanAddresses.rank("swlan0") < LanAddresses.rank("rmnet0"))
    }
}
