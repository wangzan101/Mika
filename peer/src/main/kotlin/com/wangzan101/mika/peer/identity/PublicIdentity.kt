package com.wangzan101.mika.peer.identity

import com.google.crypto.tink.subtle.Ed25519Verify
import java.security.GeneralSecurityException
import java.util.Base64

/**
 * 公开身份：只有 32 字节原始 Ed25519 公钥。验签一律走这里——好友只凭名片上的公钥
 * 就能验证 [Identity.sign] 给出的 64 字节签名。
 */
class PublicIdentity(publicKey: ByteArray) {
    private val key: ByteArray = publicKey.copyOf()

    init {
        require(key.size == KEY_BYTES) { "Ed25519 公钥必须是 32 字节" }
    }

    val id: IdentityId = IdentityId.of(key)

    /** 原始公钥的副本。 */
    val publicKey: ByteArray get() = key.copyOf()

    private val verifier = Ed25519Verify(key)

    /** 签名长度不对、内容被改、不是这个公钥签的，一律 false。 */
    fun verify(message: ByteArray, signature: ByteArray): Boolean {
        if (signature.size != SIGNATURE_BYTES) return false
        return try {
            verifier.verify(signature, message)
            true
        } catch (_: GeneralSecurityException) {
            false
        }
    }

    /** 名片与存储里的文本形式：base64url（无填充）。 */
    fun encoded(): String = base64url.encodeToString(key)

    override fun equals(other: Any?): Boolean = other is PublicIdentity && key.contentEquals(other.key)

    override fun hashCode(): Int = key.contentHashCode()

    override fun toString(): String = "PublicIdentity(${id.value})"

    companion object {
        const val KEY_BYTES = 32
        const val SIGNATURE_BYTES = 64

        private val base64url = Base64.getUrlEncoder().withoutPadding()

        /** [encoded] 的逆运算；不是合法的 32 字节公钥时抛 [IllegalArgumentException]。 */
        fun decode(text: String): PublicIdentity = PublicIdentity(Base64.getUrlDecoder().decode(text))
    }
}
