package com.wangzan101.mika.peer.identity
import kotlinx.serialization.Serializable

import com.google.crypto.tink.InsecureSecretKeyAccess
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.PublicKeySign
import com.google.crypto.tink.PublicKeyVerify
import com.google.crypto.tink.TinkJsonProtoKeysetFormat
import com.google.crypto.tink.config.TinkConfig
import com.google.crypto.tink.signature.PredefinedSignatureParameters
import java.security.MessageDigest
import java.util.Base64

/**
 * 本机身份：一对 Ed25519 密钥。身份 ID 由公钥指纹派生（短码），
 * 密钥只在本机生成与保存，不导出；备份/恢复走 [serialize] 的完整 keyset。
 */
class Identity private constructor(
    val id: IdentityId,
    private val handle: KeysetHandle,
) {
    /** 用本机私钥签名（后续配对握手 token、消息信封用）。 */
    fun sign(message: ByteArray): ByteArray =
        handle.getPrimitive(PublicKeySign::class.java).sign(message)

    /** 校验一段签名是否出自本身份的公钥（好友侧验证用）。 */
    fun verify(message: ByteArray, signature: ByteArray): Boolean = try {
        handle.publicKeysetHandle.getPrimitive(PublicKeyVerify::class.java).verify(signature, message)
        true
    } catch (e: java.security.GeneralSecurityException) {
        false
    }

    /** 完整密钥 JSON（含私钥），只允许落到本机私有存储；备份/恢复用。 */
    fun serialize(): String =
        TinkJsonProtoKeysetFormat.serializeKeyset(handle, InsecureSecretKeyAccess.get())

    companion object {
        init {
            TinkConfig.register()
        }

        /** 生成新身份。 */
        fun generate(): Identity {
            val handle = KeysetHandle.generateNew(PredefinedSignatureParameters.ED25519)
            return Identity(IdentityId.fromPublicKeyset(handle.publicKeysetHandle), handle)
        }

        /** 从备份恢复身份；内容损坏时抛异常，由调用方处理。 */
        fun deserialize(json: String): Identity {
            val handle = TinkJsonProtoKeysetFormat.parseKeyset(json, InsecureSecretKeyAccess.get())
            return Identity(IdentityId.fromPublicKeyset(handle.publicKeysetHandle), handle)
        }
    }
}

/** 身份短码：公钥指纹，形如 mika:AbCdEf1234（base64url 无填充）。 */
@Serializable
data class IdentityId(val value: String) {
    init {
        require(value.startsWith("mika:")) { "身份 ID 必须以 mika: 开头" }
    }

    companion object {
        private val base64url = Base64.getUrlEncoder().withoutPadding()

        fun fromPublicKeyset(publicHandle: KeysetHandle): IdentityId {
            val json = TinkJsonProtoKeysetFormat.serializeKeysetWithoutSecret(publicHandle)
            val digest = MessageDigest.getInstance("SHA-256").digest(json.toByteArray())
            return IdentityId("mika:" + base64url.encodeToString(digest.copyOf(16)))
        }
    }
}
