package com.wangzan101.mika.peers.run

import com.wangzan101.mika.core.device.access.AppAccessPolicy
import com.wangzan101.mika.core.device.access.AppAccessState
import com.wangzan101.mika.core.run.RunOrigin
import com.wangzan101.mika.peers.PeerText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PeerToolPortsTest {
    @Test
    fun `好友运行去掉主人私有的端口，网页搜索只在联网时给；其它来源一律照旧`() {
        for (port in PeerToolPorts.Port.entries) for (network in listOf(false, true)) {
            assertEquals("$port $network", port == PeerToolPorts.Port.WebSearch && network, PeerToolPorts.allows(RunOrigin.Peer, port, network))
            for (origin in RunOrigin.entries.filter { it != RunOrigin.Peer }) assertTrue("$origin $port", PeerToolPorts.allows(origin, port, network))
        }
    }

    @Test
    fun `App 允许名单：叠在主人的设置上、放行输入法、名单变了 revision 也变、不限时原样`() {
        val base = AppAccessPolicy { AppAccessState(blocked = setOf("bank"), revision = 7) }
        var allowed: Set<String>? = setOf("notes")
        val access = PeerAppAccess(base, { allowed }, { setOf("ime.pkg") })
        val s1 = access.current()
        assertEquals(setOf("notes", "ime.pkg"), s1.allowOnly)
        assertEquals(setOf("bank"), s1.blocked)
        assertNull(s1.denial("notes"))
        assertNull(s1.denial("ime.pkg"))
        assertEquals("app_access_not_granted", s1.denial("chat")?.code)
        allowed = setOf("notes", "chat")
        assertNotEquals(s1.revision, access.current().revision)
        allowed = emptySet()
        assertEquals("app_access_not_granted", access.current().denial("notes")?.code)
        allowed = null
        assertNull(access.current().allowOnly)
        assertEquals(7L, access.current().revision)
    }

    @Test
    fun `多行文字清洗：保留换行与缩进，去掉零宽与方向控制符，连续空行留一行`() {
        val dirty = "第一行​\n  缩进‮反转\n\n\n\n最后\u0007"
        val clean = PeerText.cleanBlock(dirty)
        assertEquals("第一行\n  缩进反转\n\n最后", clean)
        assertFalse(clean.contains('‮'))
        assertEquals(5, PeerText.cleanBlock("一二三四五六七", 5).length)
    }
}
