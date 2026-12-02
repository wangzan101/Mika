package com.wangzan101.mika.peer.crypto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.Base64

/** 握手用途：配对（首次互加好友）或日常连接（双方已是好友）。 */
@Serializable
enum class Purpose {
    @SerialName("pair") PAIR,
    @SerialName("link") LINK,
}

/**
 * 握手的四条明文帧（JSON，外面套与链路相同的长度前缀帧）。二进制字段一律 base64url 无填充。
 * 转录摘要按**实际收发的字节**计算（[HandshakeCodec.encode] 的输出原样上线），不会重新序列化。
 */
@Serializable
sealed interface HandshakeFrame {
    /** M1 发起方 → 响应方：版本、用途、临时公钥、随机数、（NFC 配对时）配对上下文。 */
    @Serializable
    @SerialName("hs1")
    data class Hello1(val v: Int, val purpose: Purpose, val e: String, val n: String, val ctx: String? = null) : HandshakeFrame

    /** M2 响应方 → 发起方：临时公钥、随机数。 */
    @Serializable
    @SerialName("hs2")
    data class Hello2(val e: String, val n: String) : HandshakeFrame

    /** M3 发起方 → 响应方：用握手密钥加密的 {身份公钥 ‖ 签名}。 */
    @Serializable
    @SerialName("hs3")
    data class AuthI(val box: String) : HandshakeFrame

    /** M4 响应方 → 发起方：同上，响应方确认接受发起方之后才发。 */
    @Serializable
    @SerialName("hs4")
    data class AuthR(val box: String) : HandshakeFrame
}

/** 握手帧的编解码。帧很小，上限 [MAX_FRAME]；任何解析错误都当作协议错误。 */
object HandshakeCodec {
    const val MAX_FRAME = 1024

    private val json = Json {
        classDiscriminator = "t"
        explicitNulls = false
        encodeDefaults = false
    }
    private val b64 = Base64.getUrlEncoder().withoutPadding()
    private val unb64 = Base64.getUrlDecoder()

    fun encode(frame: HandshakeFrame): ByteArray = json.encodeToString(HandshakeFrame.serializer(), frame).toByteArray(Charsets.UTF_8)

    fun decode(bytes: ByteArray): HandshakeFrame {
        if (bytes.size > MAX_FRAME) throw HandshakeException(HandshakeException.MALFORMED)
        return try {
            json.decodeFromString(HandshakeFrame.serializer(), bytes.toString(Charsets.UTF_8))
        } catch (_: Exception) {
            throw HandshakeException(HandshakeException.MALFORMED)
        }
    }

    internal fun b64(bytes: ByteArray): String = b64.encodeToString(bytes)

    /**
     * 解码并核对长度；[size] 为 null 时不限长度。只接受规范编码：Java 的解码器不检查末位多余的比特，
     * 改了它们的帧会解出同样的字节、却让两端的转录摘要不同——这里直接当格式错误拒掉。
     */
    internal fun bytes(text: String, size: Int? = null): ByteArray {
        val out = try {
            unb64.decode(text)
        } catch (_: IllegalArgumentException) {
            throw HandshakeException(HandshakeException.MALFORMED)
        }
        if (b64.encodeToString(out) != text) throw HandshakeException(HandshakeException.MALFORMED)
        if (size != null && out.size != size) throw HandshakeException(HandshakeException.MALFORMED)
        return out
    }
}

/** 握手失败。[code] 只用于本机日志与测试；对端拿不到任何说明（直接断开）。 */
class HandshakeException(val code: String) : Exception(code) {
    companion object {
        const val MALFORMED = "malformed"
        const val VERSION = "version"
        const val BAD_KEY = "bad_key"
        const val AUTH_FAILED = "auth_failed"
        const val REJECTED = "rejected"
        const val STATE = "state"
    }
}
