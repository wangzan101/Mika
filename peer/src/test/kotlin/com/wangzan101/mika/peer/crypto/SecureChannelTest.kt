package com.wangzan101.mika.peer.crypto

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.GeneralSecurityException
import kotlin.math.abs

class SecureChannelTest {
    private val k1 = ByteArray(32) { 1 }
    private val k2 = ByteArray(32) { 2 }

    private fun pair() = SecureChannel(k1, k2, SecureChannel.I2R, SecureChannel.R2I) to SecureChannel(k2, k1, SecureChannel.R2I, SecureChannel.I2R)

    @Test
    fun `往返，空明文也可以`() {
        val (a, b) = pair()
        assertArrayEquals("hello".toByteArray(), b.open(a.seal("hello".toByteArray())))
        assertArrayEquals(ByteArray(0), b.open(a.seal(ByteArray(0))))
        assertArrayEquals("back".toByteArray(), a.open(b.seal("back".toByteArray())))
    }

    @Test
    fun `同一明文每帧密文不同`() {
        val (a, _) = pair()
        assertNotEquals(a.seal("x".toByteArray()).toList(), a.seal("x".toByteArray()).toList())
    }

    @Test
    fun `乱序解不开`() {
        val (a, b) = pair()
        a.seal("1".toByteArray())
        val second = a.seal("2".toByteArray())
        assertThrows(GeneralSecurityException::class.java) { b.open(second) }
    }

    @Test
    fun `重放解不开`() {
        val (a, b) = pair()
        val first = a.seal("1".toByteArray())
        b.open(first)
        assertThrows(GeneralSecurityException::class.java) { b.open(first) }
    }

    @Test
    fun `丢一帧之后的下一帧解不开`() {
        val (a, b) = pair()
        b.open(a.seal("1".toByteArray()))
        a.seal("lost".toByteArray())
        assertThrows(GeneralSecurityException::class.java) { b.open(a.seal("3".toByteArray())) }
    }

    @Test
    fun `把自己发出的密文反射回来解不开（即使两个方向用同一把密钥）`() {
        val (a, _) = pair()
        assertThrows(GeneralSecurityException::class.java) { a.open(a.seal("x".toByteArray())) }
        // 方向字节单独起作用：两个方向同一把密钥、同一个序号，也解不开
        val sameKey = SecureChannel(k1, k1, SecureChannel.I2R, SecureChannel.R2I)
        assertThrows(GeneralSecurityException::class.java) { sameKey.open(sameKey.seal("x".toByteArray())) }
    }

    @Test
    fun `篡改一位解不开`() {
        val (a, b) = pair()
        val c = a.seal("hello".toByteArray())
        c[0] = (c[0].toInt() xor 1).toByte()
        assertThrows(GeneralSecurityException::class.java) { b.open(c) }
    }

    @Test
    fun `超长与过短被拒`() {
        val (a, b) = pair()
        assertThrows(IllegalArgumentException::class.java) { a.seal(ByteArray(SecureChannel.MAX_PLAIN + 1)) }
        assertThrows(IllegalArgumentException::class.java) { b.open(ByteArray(SecureChannel.TAG - 1)) }
        assertEquals(SecureChannel.MAX_PLAIN + SecureChannel.TAG, a.seal(ByteArray(SecureChannel.MAX_PLAIN)).size)
    }

    @Test
    fun `安全码恒为 6 位且大致均匀`() {
        val buckets = IntArray(10)
        val shared = ByteArray(32) { 9 }
        val n = 20_000
        repeat(n) { i ->
            val th = java.nio.ByteBuffer.allocate(32).putInt(i).array()
            val sas = KeySchedule.sas(shared, th)
            assertEquals(6, sas.length)
            assertTrue(sas.all(Char::isDigit))
            buckets[sas.last() - '0']++
        }
        val expected = n / 10.0
        val chi2 = buckets.sumOf { (it - expected) * (it - expected) / expected }
        // 自由度 9，p = 0.001 的临界值约 27.9
        assertTrue("chi2=$chi2 buckets=${buckets.toList()}", chi2 < 27.9)
        assertTrue(buckets.all { abs(it - expected) < expected * 0.15 })
    }

    @Test
    fun `握手密钥、会话密钥、安全码用的是不同标签`() {
        val shared = ByteArray(32) { 3 }
        val th = ByteArray(32) { 4 }
        val (hsI, hsR) = KeySchedule.handshake(shared, th)
        val (appI, appR) = KeySchedule.application(shared, th)
        val keys = listOf(hsI, hsR, appI, appR).map { it.toList() }
        assertEquals(4, keys.toSet().size)
    }
}
