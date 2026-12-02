package com.wangzan101.mika.peer.presence

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PresenceTagTest {
    private val key = ByteArray(32) { 5 }
    private val nonce = ByteArray(8) { 1 }
    private val t0 = 1_700_000_000_000L

    @Test
    fun `同一时段同一随机数得到同一标签，8 字节`() {
        val e = PresenceTag.epoch(t0)
        assertArrayEquals(PresenceTag.tag(key, e, nonce), PresenceTag.tag(key, e, nonce))
        assertEquals(8, PresenceTag.tag(key, e, nonce).size)
    }

    @Test
    fun `容忍相邻时段，再远就认不出`() {
        val tag = PresenceTag.tag(key, PresenceTag.epoch(t0), nonce)
        assertTrue(PresenceTag.matches(key, t0, nonce, tag))
        assertTrue(PresenceTag.matches(key, t0 + PresenceTag.EPOCH_MS, nonce, tag))
        assertTrue(PresenceTag.matches(key, t0 - PresenceTag.EPOCH_MS, nonce, tag))
        assertFalse(PresenceTag.matches(key, t0 + 2 * PresenceTag.EPOCH_MS, nonce, tag))
    }

    @Test
    fun `别的密钥、别的随机数、长度不对都认不出`() {
        val tag = PresenceTag.tag(key, PresenceTag.epoch(t0), nonce)
        assertFalse(PresenceTag.matches(ByteArray(32) { 6 }, t0, nonce, tag))
        assertFalse(PresenceTag.matches(key, t0, ByteArray(8) { 2 }, tag))
        assertFalse(PresenceTag.matches(key, t0, nonce, tag.copyOf(7)))
    }

    @Test
    fun `时段在 0 之前也正确取整`() {
        assertEquals(-1, PresenceTag.epoch(-1))
        assertEquals(0, PresenceTag.epoch(PresenceTag.EPOCH_MS - 1))
    }
}
