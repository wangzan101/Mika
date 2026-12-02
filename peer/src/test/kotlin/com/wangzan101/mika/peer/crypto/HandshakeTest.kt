package com.wangzan101.mika.peer.crypto

import com.wangzan101.mika.peer.identity.Identity
import com.wangzan101.mika.peer.identity.PublicIdentity
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.SecureRandom

class HandshakeTest {
    private val random = SecureRandom()
    private val alice = Identity.generate()
    private val bob = Identity.generate()

    private class Run(val initiator: HandshakeResult, val responder: HandshakeResult, val frames: List<ByteArray>)

    private fun run(
        initiatorId: Identity = alice,
        responderId: Identity = bob,
        purpose: Purpose = Purpose.LINK,
        ctx: ByteArray? = null,
        acceptResponder: (PublicIdentity) -> Boolean = { true },
        acceptInitiator: (Purpose, ByteArray?, PublicIdentity) -> Boolean = { _, _, _ -> true },
    ): Run {
        val i = Initiator(initiatorId, purpose, ctx, random, acceptResponder)
        val r = Responder(responderId, random, acceptInitiator)
        val m1 = i.hello1()
        val m2 = r.onHello1(m1)
        val m3 = i.onHello2(m2)
        val (m4, rResult) = r.onAuthI(m3)
        val iResult = i.onAuthR(m4)
        return Run(iResult, rResult, listOf(m1, m2, m3, m4))
    }

    @Test
    fun `日常连接：两端密钥交叉相等、安全码相同、互认身份`() {
        val run = run()
        assertArrayEquals(run.initiator.sendKey, run.responder.recvKey)
        assertArrayEquals(run.initiator.recvKey, run.responder.sendKey)
        assertEquals(run.initiator.sas, run.responder.sas)
        assertEquals(6, run.initiator.sas.length)
        assertEquals(bob.id, run.initiator.peer.id)
        assertEquals(alice.id, run.responder.peer.id)
        assertEquals(run.initiator.connectionId, run.responder.connectionId)
        assertEquals(Purpose.LINK, run.responder.purpose)
    }

    @Test
    fun `握手后的通道两个方向都能用`() {
        val run = run()
        val a = run.initiator.channel()
        val b = run.responder.channel()
        assertArrayEquals("hi".toByteArray(), b.open(a.seal("hi".toByteArray())))
        assertArrayEquals("yo".toByteArray(), a.open(b.seal("yo".toByteArray())))
    }

    @Test
    fun `配对：上下文交给响应方核对`() {
        val ctx = ByteArray(32) { 7 }
        var seen: ByteArray? = null
        val run = run(purpose = Purpose.PAIR, ctx = ctx, acceptInitiator = { p, c, _ -> seen = c; p == Purpose.PAIR })
        assertArrayEquals(ctx, seen)
        assertEquals(Purpose.PAIR, run.initiator.purpose)
    }

    @Test
    fun `陌生人日常连接：在 M3 之后被拒，拿不到 M4`() {
        val i = Initiator(alice, Purpose.LINK, null, random) { true }
        val r = Responder(bob, random) { _, _, peer -> peer.id == Identity.generate().id }
        val m3 = i.onHello2(r.onHello1(i.hello1()))
        val e = assertThrows(HandshakeException::class.java) { r.onAuthI(m3) }
        assertEquals(HandshakeException.REJECTED, e.code)
    }

    @Test
    fun `发起方只接受想连的那位：换了响应方被拒`() {
        val e = assertThrows(HandshakeException::class.java) {
            run(acceptResponder = { it.id == Identity.generate().id })
        }
        assertEquals(HandshakeException.REJECTED, e.code)
    }

    @Test
    fun `篡改任一帧的任一字节都失败`() {
        val reference = run().frames
        for (frameIndex in 0..3) {
            for (pos in reference[frameIndex].indices step 7) {
                val i = Initiator(alice, Purpose.LINK, null, random) { true }
                val r = Responder(bob, random) { _, _, _ -> true }
                val failed = try {
                    var m1 = i.hello1()
                    if (frameIndex == 0) m1 = flip(m1, pos)
                    var m2 = r.onHello1(m1)
                    if (frameIndex == 1) m2 = flip(m2, pos)
                    var m3 = i.onHello2(m2)
                    if (frameIndex == 2) m3 = flip(m3, pos)
                    var (m4, _) = r.onAuthI(m3)
                    if (frameIndex == 3) m4 = flip(m4, pos)
                    i.onAuthR(m4)
                    false
                } catch (_: HandshakeException) {
                    true
                }
                // M1/M2 是明文：改到的若恰好是不影响语义的字节（如 JSON 里无关的空白不存在，这里每个字节都有意义），
                // 也会因为转录摘要不同而在后续签名处失败。
                assertTrue("frame $frameIndex byte $pos should fail", failed)
            }
        }
    }

    @Test
    fun `重放旧的 M1 与 M3：响应方换了新临时密钥，在 M3 处失败`() {
        val i = Initiator(alice, Purpose.LINK, null, random) { true }
        val r = Responder(bob, random) { _, _, _ -> true }
        val m1 = i.hello1()
        val m3 = i.onHello2(r.onHello1(m1))
        r.onAuthI(m3)

        val replayed = Responder(bob, random) { _, _, _ -> true }
        replayed.onHello1(m1)
        val e = assertThrows(HandshakeException::class.java) { replayed.onAuthI(m3) }
        assertEquals(HandshakeException.AUTH_FAILED, e.code)
    }

    @Test
    fun `局域网配对的中间人：两端安全码不同，看到的也不是对方`() {
        val mallory = Identity.generate()
        val left = run(initiatorId = alice, responderId = mallory, purpose = Purpose.PAIR)
        val right = run(initiatorId = mallory, responderId = bob, purpose = Purpose.PAIR)
        assertNotEquals(left.initiator.sas, right.responder.sas)
        assertEquals(mallory.id, left.initiator.peer.id)
        assertEquals(mallory.id, right.responder.peer.id)
    }

    @Test
    fun `版本不对、帧不对、顺序不对、低阶点都按协议错误处理`() {
        val r = Responder(bob, random) { _, _, _ -> true }
        val hello = String(Initiator(alice, Purpose.LINK, null, random) { true }.hello1()).replace("\"v\":1", "\"v\":2")
        assertEquals(HandshakeException.VERSION, assertThrows(HandshakeException::class.java) { r.onHello1(hello.toByteArray()) }.code)

        val r2 = Responder(bob, random) { _, _, _ -> true }
        assertEquals(HandshakeException.MALFORMED, assertThrows(HandshakeException::class.java) { r2.onHello1("{}".toByteArray()) }.code)

        val i = Initiator(alice, Purpose.LINK, null, random) { true }
        assertEquals(HandshakeException.STATE, assertThrows(HandshakeException::class.java) { i.onAuthR(ByteArray(4)) }.code)

        val zero = HandshakeCodec.b64(ByteArray(32))
        val lowOrder = """{"t":"hs1","v":1,"purpose":"link","e":"$zero","n":"${HandshakeCodec.b64(ByteArray(16))}"}"""
        val r3 = Responder(bob, random) { _, _, _ -> true }
        assertEquals(HandshakeException.BAD_KEY, assertThrows(HandshakeException::class.java) { r3.onHello1(lowOrder.toByteArray()) }.code)
    }

    @Test
    fun `配对上下文长度必须是 32 字节`() {
        assertThrows(IllegalArgumentException::class.java) { Initiator(alice, Purpose.PAIR, ByteArray(16), random) { true } }
    }

    private fun flip(bytes: ByteArray, pos: Int): ByteArray = bytes.copyOf().also { it[pos] = (it[pos].toInt() xor 0x01).toByte() }
}
