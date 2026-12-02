package com.wangzan101.mika.peer.crypto

import java.nio.ByteBuffer
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 握手之后的记录层：每帧 AES-256-GCM，nonce = 方向字节 ‖ 3 字节 0 ‖ 64 位递增序号（不上线，两端各自计数）。
 * TCP 保序，所以收方要求序号严格递增：乱序、重放、丢帧之后的下一帧都解不开。方向字节同时进 nonce 与关联数据，
 * 把一个方向的密文反射回去也解不开。任何解密失败调用方都要立即断开，不重试。
 */
class SecureChannel(sendKey: ByteArray, recvKey: ByteArray, private val sendDir: Byte, private val recvDir: Byte) {
    private val send = SecretKeySpec(sendKey.copyOf(), "AES")
    private val recv = SecretKeySpec(recvKey.copyOf(), "AES")
    private var sendSeq = 0L
    private var recvSeq = 0L

    init {
        require(sendKey.size == 32 && recvKey.size == 32) { "会话密钥必须是 32 字节" }
        require(sendDir != recvDir) { "两个方向必须不同" }
    }

    @Synchronized
    fun seal(plain: ByteArray): ByteArray {
        require(plain.size <= MAX_PLAIN) { "单帧明文最多 $MAX_PLAIN 字节" }
        check(sendSeq != Long.MAX_VALUE) { "sequence exhausted" }
        return gcm(Cipher.ENCRYPT_MODE, send, sendDir, sendSeq++).doFinal(plain)
    }

    /** 认证失败抛 [javax.crypto.AEADBadTagException]（GeneralSecurityException）；长度越界抛 [IllegalArgumentException]。 */
    @Synchronized
    fun open(cipherText: ByteArray): ByteArray {
        require(cipherText.size in TAG..MAX_PLAIN + TAG) { "密文长度越界" }
        check(recvSeq != Long.MAX_VALUE) { "sequence exhausted" }
        return gcm(Cipher.DECRYPT_MODE, recv, recvDir, recvSeq++).doFinal(cipherText)
    }

    private fun gcm(mode: Int, key: SecretKeySpec, dir: Byte, seq: Long): Cipher {
        val nonce = ByteBuffer.allocate(12).put(dir).put(ByteArray(3)).putLong(seq).array()
        return Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, key, GCMParameterSpec(128, nonce))
            updateAAD(byteArrayOf(dir))
        }
    }

    companion object {
        /** 单帧明文上限 1 MiB；更大的内容（图片、文件）走分块。 */
        const val MAX_PLAIN = 1 shl 20
        const val TAG = 16
        const val I2R: Byte = 0x01
        const val R2I: Byte = 0x02
    }
}
