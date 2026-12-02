package com.wangzan101.mika.peer.identity

import kotlinx.serialization.Serializable
import java.security.MessageDigest
import java.util.Base64

/**
 * 身份 ID：`mika:` + base64url（无填充）(SHA-256("mika-peer-id-v1" ‖ 原始 32 字节 Ed25519 公钥) 的前 16 字节)。
 * 只依赖公钥本身，不依赖任何库的序列化格式：同一公钥永远得到同一个 ID。存储与比较用完整值，界面显示 [short]。
 */
@Serializable
data class IdentityId(val value: String) {
    init {
        require(value.startsWith(PREFIX) && value.length == LENGTH) { "身份 ID 格式不对" }
    }

    /** 界面上的短码：`mika:AbCd·EfGh`（前 8 位分两组）。 */
    fun short(): String = PREFIX + value.substring(PREFIX.length, PREFIX.length + 8).chunked(4).joinToString("·")

    companion object {
        const val PREFIX = "mika:"

        /** 16 字节摘要的 base64url（无填充）是 22 个字符。 */
        const val LENGTH = PREFIX.length + 22

        /** 域分隔串；以后换派生规则时改版本号，旧 ID 不会与新 ID 撞上。 */
        private val DOMAIN = "mika-peer-id-v1".toByteArray(Charsets.US_ASCII)
        private val base64url = Base64.getUrlEncoder().withoutPadding()

        /** 原始 32 字节 Ed25519 公钥 → ID。 */
        fun of(publicKey: ByteArray): IdentityId {
            require(publicKey.size == PublicIdentity.KEY_BYTES) { "Ed25519 公钥必须是 32 字节" }
            val digest = MessageDigest.getInstance("SHA-256").run {
                update(DOMAIN)
                update(publicKey)
                digest()
            }
            return IdentityId(PREFIX + base64url.encodeToString(digest.copyOf(16)))
        }
    }
}
