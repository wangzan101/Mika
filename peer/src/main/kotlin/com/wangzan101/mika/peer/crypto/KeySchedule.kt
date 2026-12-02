package com.wangzan101.mika.peer.crypto

import com.google.crypto.tink.subtle.Hkdf
import java.nio.ByteBuffer
import java.security.MessageDigest

/**
 * 握手的密钥派生（HKDF-SHA256）与转录摘要。所有标签都以 [PROTOCOL] 开头，协议改动时连同版本号一起改。
 */
object KeySchedule {
    const val PROTOCOL = "mika-peer/1"

    /** 握手密钥：发起方用 k_i 加密 M3，响应方用 k_r 加密 M4。各 32 字节，各只用一次。 */
    fun handshake(shared: ByteArray, th2: ByteArray): Pair<ByteArray, ByteArray> = split(hkdf(shared, th2, "hs", 64))

    /** 会话密钥：发起方 → 响应方、响应方 → 发起方 各一把 32 字节。 */
    fun application(shared: ByteArray, th4: ByteArray): Pair<ByteArray, ByteArray> = split(hkdf(shared, th4, "app", 64))

    /** 6 位安全码：4 字节大端无符号整数 mod 10⁶，补零到 6 位。界面上显示成「123 456」。 */
    fun sas(shared: ByteArray, th4: ByteArray): String {
        val b = hkdf(shared, th4, "sas", 4)
        val v = ((b[0].toLong() and 0xff) shl 24) or ((b[1].toLong() and 0xff) shl 16) or
            ((b[2].toLong() and 0xff) shl 8) or (b[3].toLong() and 0xff)
        return "%06d".format(v % 1_000_000)
    }

    /** 签名前缀：发起方签 `label("I") ‖ th2`，响应方签 `label("R") ‖ th3`，两边的签名互相不能挪用。 */
    fun signatureLabel(role: String): ByteArray = "$PROTOCOL $role".toByteArray(Charsets.US_ASCII)

    /** th2 = SHA-256(PROTOCOL ‖ len‖M1 ‖ len‖M2)；每段带 4 字节大端长度，拼接没有歧义。 */
    fun transcript2(m1: ByteArray, m2: ByteArray): ByteArray =
        sha256(PROTOCOL.toByteArray(Charsets.US_ASCII), framed(m1), framed(m2))

    /** th3 = SHA-256(th2 ‖ len‖M3)，th4 = SHA-256(th3 ‖ len‖M4)。 */
    fun extend(previous: ByteArray, frame: ByteArray): ByteArray = sha256(previous, framed(frame))

    private fun hkdf(ikm: ByteArray, salt: ByteArray, label: String, size: Int): ByteArray =
        Hkdf.computeHkdf("HMACSHA256", ikm, salt, "$PROTOCOL $label".toByteArray(Charsets.US_ASCII), size)

    private fun split(okm: ByteArray): Pair<ByteArray, ByteArray> =
        okm.copyOfRange(0, 32) to okm.copyOfRange(32, 64).also { okm.fill(0) }

    private fun framed(bytes: ByteArray): ByteArray = ByteBuffer.allocate(4 + bytes.size).putInt(bytes.size).put(bytes).array()

    private fun sha256(vararg parts: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").run {
            parts.forEach(::update)
            digest()
        }
}
