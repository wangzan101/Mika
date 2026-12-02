package com.wangzan101.mika.peer.wire

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException

class WireTest {
    @Test
    fun `信封与正文往返`() {
        val card = Card(
            name = "小王",
            agents = listOf(CardAgent("a-1", "助手", "简介", listOf("app.operate"))),
            presenceKey = "AAAA",
            features = Features.CURRENT,
        )
        val e = WireJson.envelope(MessageTypes.CARD, Card.serializer(), card)
        val back = WireJson.decode(WireJson.encode(e))
        assertEquals(e, back)
        assertEquals(card, WireJson.body(back, Card.serializer()))
    }

    @Test
    fun `P1 的每种正文往返`() {
        listOf(
            WireJson.envelope(MessageTypes.BYE, Bye.serializer(), Bye(Bye.UNFRIEND)),
            WireJson.envelope(MessageTypes.PAIR_CONFIRM, PairConfirm.serializer(), PairConfirm(true)),
            WireJson.envelope(MessageTypes.NACK, Nack.serializer(), Nack(Nack.UNSUPPORTED)),
            WireJson.bare(MessageTypes.PING),
            WireJson.bare(MessageTypes.CARD_GET),
        ).forEach { assertEquals(it, WireJson.decode(WireJson.encode(it))) }
    }

    @Test
    fun `未知字段忽略，缺必填字段是 bad_request`() {
        val e = WireJson.decode("""{"t":"pair.confirm","id":"1","body":{"ok":true,"future":1},"extra":"x"}""".toByteArray())
        assertEquals(PairConfirm(true), WireJson.body(e, PairConfirm.serializer()))
        val missing = WireJson.decode("""{"t":"pair.confirm","id":"2","body":{}}""".toByteArray())
        assertEquals(Nack.BAD_REQUEST, assertThrows(WireException::class.java) { WireJson.body(missing, PairConfirm.serializer()) }.code)
    }

    @Test
    fun `外层解不开是 bad_envelope`() {
        assertEquals(Nack.BAD_ENVELOPE, assertThrows(WireException::class.java) { WireJson.decode("not json".toByteArray()) }.code)
        assertEquals(Nack.BAD_ENVELOPE, assertThrows(WireException::class.java) { WireJson.decode("""{"id":"1"}""".toByteArray()) }.code)
    }

    @Test
    fun `ack 与 nack 引用原消息编号`() {
        val e = WireJson.envelope(MessageTypes.PAIR_CONFIRM, PairConfirm.serializer(), PairConfirm(false))
        assertEquals(e.id, WireJson.ack(e).re)
        val nack = WireJson.nack(e, Nack.UNSUPPORTED)
        assertEquals(e.id, nack.re)
        assertEquals(Nack(Nack.UNSUPPORTED), WireJson.body(nack, Nack.serializer()))
        assertNull(e.re)
    }

    @Test
    fun `需要 ack 的类型`() {
        assertTrue(MessageTypes.needsAck(MessageTypes.PAIR_CONFIRM))
        assertTrue(MessageTypes.needsAck("session.request"))
        assertTrue(MessageTypes.needsAck("chat.in"))
        assertFalse(MessageTypes.needsAck(MessageTypes.PING))
        assertFalse(MessageTypes.needsAck("run.step"))
    }

    @Test
    fun `去重：见过的编号只处理一次，容量与过期`() {
        var now = 0L
        val ids = RecentIds(capacity = 3, ttlMs = 100, clock = { now })
        assertTrue(ids.add("a"))
        assertFalse(ids.add("a"))
        assertTrue(ids.add("b"))
        assertTrue(ids.add("c"))
        assertTrue(ids.add("d"))       // 超出容量，最旧的 a 被丢掉
        assertTrue(ids.add("a"))
        now = 1_000
        assertTrue(ids.add("b"))       // 过期了，当新的处理
    }

    @Test
    fun `帧：长度前缀往返，超长与截断报错`() {
        val out = ByteArrayOutputStream()
        FrameCodec.write(out, "one".toByteArray())
        FrameCodec.write(out, ByteArray(0))
        val input = ByteArrayInputStream(out.toByteArray())
        assertArrayEquals("one".toByteArray(), FrameCodec.read(input))
        assertArrayEquals(ByteArray(0), FrameCodec.read(input))
        assertThrows(EOFException::class.java) { FrameCodec.read(input) }

        val huge = byteArrayOf(0x7f, 0, 0, 0)
        assertThrows(FrameTooLarge::class.java) { FrameCodec.read(ByteArrayInputStream(huge)) }
        val negative = byteArrayOf(0xff.toByte(), 0, 0, 0)
        assertThrows(FrameTooLarge::class.java) { FrameCodec.read(ByteArrayInputStream(negative)) }
        val truncated = byteArrayOf(0, 0, 0, 5, 1, 2)
        assertThrows(EOFException::class.java) { FrameCodec.read(ByteArrayInputStream(truncated)) }
        assertThrows(FrameTooLarge::class.java) { FrameCodec.read(ByteArrayInputStream(byteArrayOf(0, 0, 4, 1)), max = 1024) }
    }
}
