package com.wangzan101.mika.peer.pairing

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingTest {
    private fun key(b: Int) = ByteArray(32) { b.toByte() }
    private fun nonce(b: Int) = ByteArray(16) { b.toByte() }
    private val ip = { s: String -> parseIpv4(s)!! }

    private fun full() = BootstrapPayload(
        publicKey = key(1),
        nonce = nonce(2),
        nickname = "小王 👋",
        lan = listOf(LanEndpoint(ip("192.168.1.20"), 24, 40123), LanEndpoint(ip("10.0.0.5"), 8, 40123)),
        hotspot = HotspotInfo("DIRECT-mika", "passw0rd-123", wpa3 = true),
        hotspotEndpoint = HotspotEndpoint(ip("192.168.49.1"), 40999),
        features = 3,
    )

    // ---- 引导包 ----

    @Test
    fun `引导包往返（全字段与最小字段）`() {
        val p = full()
        val back = BootstrapPayload.decode(p.encode())
        assertArrayEquals(p.publicKey, back.publicKey)
        assertArrayEquals(p.nonce, back.nonce)
        assertEquals(p.nickname, back.nickname)
        assertEquals(p.lan, back.lan)
        assertEquals(p.hotspot, back.hotspot)
        assertEquals(p.hotspotEndpoint, back.hotspotEndpoint)
        assertEquals(3, back.features)

        val minimal = BootstrapPayload.decode(BootstrapPayload(key(5), nonce(6)).encode())
        assertNull(minimal.nickname)
        assertTrue(minimal.lan.isEmpty())
        assertNull(minimal.hotspot)
        assertTrue(full().encode().size <= BootstrapPayload.MAX_BYTES)
    }

    @Test
    fun `昵称按字符边界截断到 48 字节`() {
        val long = "好".repeat(30)   // 每个 3 字节
        val back = BootstrapPayload.decode(BootstrapPayload(key(1), nonce(2), nickname = long).encode())
        assertEquals("好".repeat(16), back.nickname)
        val emoji = "a" + "😀".repeat(20)  // 每个 4 字节，不能切在中间
        val e = BootstrapPayload.decode(BootstrapPayload(key(1), nonce(2), nickname = emoji).encode()).nickname!!
        assertEquals("a" + "😀".repeat(11), e)
    }

    @Test
    fun `未知类型跳过`() {
        val bytes = BootstrapPayload(key(1), nonce(2)).encode() + byteArrayOf(0x7e, 2, 9, 9)
        assertArrayEquals(key(1), BootstrapPayload.decode(bytes).publicKey)
    }

    @Test
    fun `缺必填、长度不符、魔数不对、超长、坏 UTF-8 都拒绝`() {
        val good = BootstrapPayload(key(1), nonce(2)).encode()
        val noNonce = good.copyOf(3 + 2 + 32)
        assertThrows(BootstrapException::class.java) { BootstrapPayload.decode(noNonce) }
        assertThrows(BootstrapException::class.java) { BootstrapPayload.decode(good.copyOf(good.size - 1)) }
        assertThrows(BootstrapException::class.java) { BootstrapPayload.decode(byteArrayOf('X'.code.toByte()) + good.copyOfRange(1, good.size)) }
        assertThrows(BootstrapException::class.java) { BootstrapPayload.decode(good + ByteArray(600)) }
        val badKeyLength = byteArrayOf('M'.code.toByte(), 'K'.code.toByte(), 1, 0x01, 31) + ByteArray(31)
        assertThrows(BootstrapException::class.java) { BootstrapPayload.decode(badKeyLength) }
        val badUtf8 = good + byteArrayOf(0x03, 2, 0xC3.toByte(), 0x28)
        assertThrows(BootstrapException::class.java) { BootstrapPayload.decode(badUtf8) }
        val zeroPort = good + byteArrayOf(0x04, 7, 10, 0, 0, 1, 8, 0, 0)
        assertThrows(BootstrapException::class.java) { BootstrapPayload.decode(zeroPort) }
    }

    // ---- 配对上下文与传输选择 ----

    @Test
    fun `配对上下文两端算出同一个值，换了随机数就不同`() {
        val a = BootstrapPayload(key(1), nonce(2))
        val b = BootstrapPayload(key(3), nonce(4))
        assertArrayEquals(PairingContext.of(a, b), PairingContext.of(b, a))
        assertEquals(32, PairingContext.of(a, b).size)
        assertNotEquals(PairingContext.of(a, b).toList(), PairingContext.of(a, BootstrapPayload(key(3), nonce(5))).toList())
    }

    @Test
    fun `传输选择：两端结论互补（枚举所有组合）`() {
        val lanA = listOf(LanEndpoint(ip("192.168.1.20"), 24, 4000))
        val lanSame = listOf(LanEndpoint(ip("192.168.1.30"), 24, 5000))
        val lanOther = listOf(LanEndpoint(ip("10.1.2.3"), 24, 5000))
        val hotA = HotspotInfo("A-hot", "aaaaaaaa", false) to HotspotEndpoint(ip("192.168.43.1"), 4001)
        val hotB = HotspotInfo("B-hot", "bbbbbbbb", false) to HotspotEndpoint(ip("192.168.44.1"), 5001)
        for (aLan in listOf(emptyList(), lanA)) for (bLan in listOf(emptyList(), lanSame, lanOther))
            for (aHot in listOf(null, hotA)) for (bHot in listOf(null, hotB))
                for ((ka, kb) in listOf(1 to 2, 2 to 1)) {
                    val a = BootstrapPayload(key(ka), nonce(1), lan = aLan, hotspot = aHot?.first, hotspotEndpoint = aHot?.second)
                    val b = BootstrapPayload(key(kb), nonce(2), lan = bLan, hotspot = bHot?.first, hotspotEndpoint = bHot?.second)
                    val pa = TransportChoice.choose(a, b)
                    val pb = TransportChoice.choose(b, a)
                    val label = "aLan=$aLan bLan=$bLan aHot=${aHot != null} bHot=${bHot != null} keys=$ka/$kb → $pa / $pb"
                    when (pa) {
                        is TransportPlan.Lan -> {
                            assertTrue(label, pb is TransportPlan.Lan && pb.server != pa.server)
                            val client = if (pa.server) pb as TransportPlan.Lan else pa
                            val server = if (pa.server) a else b
                            assertTrue(label, server.lan.contains(client.connectTo))
                        }
                        is TransportPlan.JoinHotspot -> assertEquals(label, TransportPlan.HostHotspot, pb)
                        TransportPlan.HostHotspot -> assertTrue(label, pb is TransportPlan.JoinHotspot)
                        TransportPlan.NeedHotspot -> assertEquals(label, TransportPlan.NeedHotspot, pb)
                    }
                    if (aLan.isNotEmpty() && bLan == lanSame) assertTrue(label, pa is TransportPlan.Lan)
                }
    }

    @Test
    fun `网段判断按较短的前缀`() {
        assertTrue(LanEndpoint(ip("192.168.1.2"), 24, 1).sameSubnet(LanEndpoint(ip("192.168.1.200"), 24, 1)))
        assertTrue(LanEndpoint(ip("10.1.2.3"), 8, 1).sameSubnet(LanEndpoint(ip("10.9.9.9"), 24, 1)))
        assertTrue(!LanEndpoint(ip("192.168.1.2"), 24, 1).sameSubnet(LanEndpoint(ip("192.168.2.2"), 24, 1)))
        assertNull(parseIpv4("1.2.3"))
        assertNull(parseIpv4("1.2.3.256"))
        assertEquals("192.168.1.20", LanEndpoint(ip("192.168.1.20"), 24, 1).host())
    }

    // ---- APDU ----

    @Test
    fun `卡方与读方直接对接，双向交换（多块）`() {
        val cardPayload = ByteArray(450) { it.toByte() }
        val readerPayload = ByteArray(230) { (255 - it).toByte() }
        var cardGot: ByteArray? = null
        val card = ApduProtocol.Card(cardPayload) { cardGot = it }
        val readerGot = ApduProtocol.Reader(readerPayload).exchange(card::handle)
        assertArrayEquals(cardPayload, readerGot)
        assertArrayEquals(readerPayload, cardGot)
    }

    @Test
    fun `未 SELECT、AID 不对、序号不对、超长都拒绝`() {
        val card = ApduProtocol.Card(ByteArray(10)) {}
        assertArrayEquals(ApduProtocol.SW_CONDITIONS, card.handle(byteArrayOf(0x80.toByte(), 0x20, 0, 0, 0)))
        val wrongAid = byteArrayOf(0x00, 0xA4.toByte(), 0x04, 0x00, 0x07, 1, 2, 3, 4, 5, 6, 7, 0x00)
        assertArrayEquals(ApduProtocol.SW_NOT_FOUND, card.handle(wrongAid))
        assertArrayEquals(byteArrayOf(ApduProtocol.VERSION) + ApduProtocol.SW_OK, card.handle(ApduProtocol.selectApdu()))
        val outOfOrder = byteArrayOf(0x80.toByte(), 0x10, 1, 1, 2, 9, 9)
        assertArrayEquals(ApduProtocol.SW_WRONG_P1P2, card.handle(outOfOrder))
        val tooLong = byteArrayOf(0x80.toByte(), 0x10, 0, 0, 201.toByte()) + ByteArray(201)
        assertArrayEquals(ApduProtocol.SW_WRONG_LENGTH, card.handle(tooLong))
        assertArrayEquals(ApduProtocol.SW_WRONG_P1P2, card.handle(byteArrayOf(0x80.toByte(), 0x20, 5, 0, 0)))
        assertArrayEquals(ApduProtocol.SW_INS_NOT_SUPPORTED, card.handle(byteArrayOf(0x80.toByte(), 0x55, 0, 0, 0)))
    }

    @Test
    fun `重新 SELECT 清空半截的数据，读方遇到异常应答报错`() {
        var got: ByteArray? = null
        val card = ApduProtocol.Card(ByteArray(5)) { got = it }
        card.handle(ApduProtocol.selectApdu())
        card.handle(byteArrayOf(0x80.toByte(), 0x10, 0, 0, 2, 1, 1))
        val payload = ByteArray(3) { 7 }
        assertArrayEquals(ByteArray(5), ApduProtocol.Reader(payload).exchange(card::handle))
        assertArrayEquals(payload, got)

        assertThrows(ApduException::class.java) { ApduProtocol.Reader(payload).exchange { ApduProtocol.SW_NOT_FOUND } }
    }
}
