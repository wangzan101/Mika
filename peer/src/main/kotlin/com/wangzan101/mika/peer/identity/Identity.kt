package com.wangzan101.mika.peer.identity

import com.google.crypto.tink.subtle.Ed25519Sign
import java.security.GeneralSecurityException

/**
 * 本机身份：一对 Ed25519 密钥，用原始格式（不经 Tink keyset，不带输出前缀）。
 * - 身份 ID 由 32 字节原始公钥派生（[IdentityId.of]），与任何库的序列化格式无关；
 * - 签名是 64 字节原始签名，好友只凭名片上的公钥（[PublicIdentity]）即可验证；
 * - 私钥只经 [serializeSecret] 交给 app 侧加密落盘，不进网络消息、日志与诊断。
 */
class Identity private constructor(private val seed: ByteArray) : Signer {
    private val signer = Ed25519Sign(seed)

    /** 公开部分：名片、引导包、握手都只带它。 */
    val public: PublicIdentity = PublicIdentity(Ed25519Sign.KeyPair.newKeyPairFromSeed(seed).publicKey)

    val id: IdentityId get() = public.id

    /** 原始 32 字节公钥的副本。 */
    override val publicKey: ByteArray get() = public.publicKey

    /** 64 字节原始签名；用 [PublicIdentity.verify] 验证。 */
    override fun sign(message: ByteArray): ByteArray = signer.sign(message)

    /** 私钥的落盘格式：1 字节版本号 + 32 字节种子。只交给 app 侧加密保存。 */
    fun serializeSecret(): ByteArray = byteArrayOf(SECRET_V1) + seed

    /** 不打印任何密钥材料。 */
    override fun toString(): String = "Identity(${id.value})"

    companion object {
        private const val SECRET_V1: Byte = 1
        private const val SEED_BYTES = 32

        /** 生成新身份（系统安全随机数）。 */
        fun generate(): Identity = Identity(Ed25519Sign.KeyPair.newKeyPair().privateKey)

        /** 从 [serializeSecret] 的输出恢复；版本或长度不对时抛 [GeneralSecurityException]，由调用方进入「身份不可用」。 */
        fun fromSecret(secret: ByteArray): Identity {
            if (secret.size != 1 + SEED_BYTES || secret[0] != SECRET_V1) {
                throw GeneralSecurityException("unsupported identity secret")
            }
            return Identity(secret.copyOfRange(1, secret.size))
        }
    }
}
