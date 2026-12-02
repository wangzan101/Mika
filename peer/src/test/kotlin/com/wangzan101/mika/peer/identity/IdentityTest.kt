package com.wangzan101.mika.peer.identity

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.GeneralSecurityException

class IdentityTest {

    // RFC 8032 §7.1 TEST 1：固定种子 → 固定公钥与空消息的签名（Ed25519 签名是确定性的）。
    private val rfcSeed = hex("9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60")
    private val rfcPublic = hex("d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a")
    private val rfcSignature = hex(
        "e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e065224901555fb8821590a33bacc61e39701cf9b46bd25bf5f0595bbe24655141438e7a100b",
    )
    private val rfcIdentity = Identity.fromSecret(byteArrayOf(1) + rfcSeed)

    @Test
    fun `固定公钥派生出固定 ID（防派生规则被无意改动）`() {
        assertEquals(IdentityId("mika:nrICaPScg1vzn3_31zZWKQ"), IdentityId.of(rfcPublic))
        assertEquals("mika:nrIC·aPSc", IdentityId.of(rfcPublic).short())
    }

    @Test
    fun `原始种子得到 RFC 8032 的公钥与签名`() {
        assertArrayEquals(rfcPublic, rfcIdentity.publicKey)
        assertArrayEquals(rfcSignature, rfcIdentity.sign(ByteArray(0)))
        assertEquals(IdentityId.of(rfcPublic), rfcIdentity.id)
    }

    @Test
    fun `签名是 64 字节且只凭公钥即可验证`() {
        val identity = Identity.generate()
        val message = "hello".toByteArray()
        val signature = identity.sign(message)
        assertEquals(64, signature.size)
        assertTrue(PublicIdentity(identity.publicKey).verify(message, signature))
    }

    @Test
    fun `改一位消息或签名都验不过`() {
        val identity = Identity.generate()
        val signature = identity.sign("hello".toByteArray())
        assertFalse(identity.public.verify("hellp".toByteArray(), signature))
        val flipped = signature.copyOf().also { it[10] = (it[10].toInt() xor 1).toByte() }
        assertFalse(identity.public.verify("hello".toByteArray(), flipped))
    }

    @Test
    fun `签名长度不对直接验不过`() {
        val identity = Identity.generate()
        val signature = identity.sign("m".toByteArray())
        assertFalse(identity.public.verify("m".toByteArray(), signature.copyOf(63)))
        assertFalse(identity.public.verify("m".toByteArray(), signature + 0))
    }

    @Test
    fun `不同身份互不可验`() {
        val a = Identity.generate()
        val b = Identity.generate()
        assertNotEquals(a.id, b.id)
        assertFalse(b.public.verify("m".toByteArray(), a.sign("m".toByteArray())))
    }

    @Test
    fun `私钥落盘格式往返后身份不变且签名可验`() {
        val identity = Identity.generate()
        val restored = Identity.fromSecret(identity.serializeSecret())
        assertEquals(identity.id, restored.id)
        assertTrue(identity.public.verify("m".toByteArray(), restored.sign("m".toByteArray())))
    }

    @Test
    fun `不认识的私钥格式明确报错而不是换新`() {
        val secret = Identity.generate().serializeSecret()
        assertThrows(GeneralSecurityException::class.java) { Identity.fromSecret(secret.copyOf(32)) }
        assertThrows(GeneralSecurityException::class.java) { Identity.fromSecret(byteArrayOf(2) + secret.copyOfRange(1, 33)) }
        assertThrows(GeneralSecurityException::class.java) { Identity.fromSecret("""{"primaryKeyId":1}""".toByteArray()) }
    }

    @Test
    fun `公开身份的文本形式往返`() {
        val identity = Identity.generate()
        val decoded = PublicIdentity.decode(identity.public.encoded())
        assertEquals(identity.public, decoded)
        assertEquals(identity.id, decoded.id)
        assertEquals("11qYAYKxCrfVS_7TyWQHOg7hcvPapiMlrwIaaPcHURo", PublicIdentity(rfcPublic).encoded())
    }

    @Test
    fun `身份 ID 与公钥的格式校验`() {
        assertThrows(IllegalArgumentException::class.java) { IdentityId("mika:short") }
        assertThrows(IllegalArgumentException::class.java) { IdentityId("peer:nrICaPScg1vzn3_31zZWKQ") }
        assertThrows(IllegalArgumentException::class.java) { IdentityId.of(ByteArray(31)) }
        assertThrows(IllegalArgumentException::class.java) { PublicIdentity(ByteArray(33)) }
    }

    @Test
    fun `toString 不带密钥材料`() {
        val identity = Identity.generate()
        assertEquals("Identity(${identity.id.value})", identity.toString())
    }

    private fun hex(s: String): ByteArray = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}
