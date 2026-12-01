package com.wangzan101.mika.peer.identity

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IdentityTest {

    @Test
    fun `生成的身份带 mika 前缀`() {
        val identity = Identity.generate()
        assertTrue(identity.id.value.startsWith("mika:"))
    }

    @Test
    fun `同一身份指纹稳定`() {
        val identity = Identity.generate()
        assertEquals(identity.id, identity.id)
    }

    @Test
    fun `签名与验签往返`() {
        val identity = Identity.generate()
        val message = "hello".toByteArray()
        val signature = identity.sign(message)
        assertTrue(identity.verify(message, signature))
    }

    @Test
    fun `消息被篡改后验签失败`() {
        val identity = Identity.generate()
        val signature = identity.sign("hello".toByteArray())
        assertFalse(identity.verify("hellp".toByteArray(), signature))
    }

    @Test
    fun `序列化往返后身份不变且仍可验签`() {
        val identity = Identity.generate()
        val restored = Identity.deserialize(identity.serialize())
        assertEquals(identity.id, restored.id)
        val signature = identity.sign("m".toByteArray())
        assertTrue(restored.verify("m".toByteArray(), signature))
    }

    @Test
    fun `不同身份互不可验`() {
        val a = Identity.generate()
        val b = Identity.generate()
        val signature = a.sign("m".toByteArray())
        assertFalse(b.verify("m".toByteArray(), signature))
    }
}
