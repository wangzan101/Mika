package com.wangzan101.mika.peer.presence

import java.nio.ByteBuffer
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * 匿名在线标签：局域网广播里只有随机数 `n` 与 `h = HMAC-SHA256(在线标签密钥, 时段 ‖ n)` 的前 8 字节，
 * 没有身份 ID 与昵称。只有拿到密钥的好友认得出；时段每 15 分钟一换，换时段时 `n` 与服务名也换。
 */
object PresenceTag {
    const val EPOCH_MS = 15 * 60_000L
    const val TAG_BYTES = 8
    const val NONCE_BYTES = 8
    const val KEY_BYTES = 32

    fun epoch(nowMs: Long): Long = Math.floorDiv(nowMs, EPOCH_MS)

    fun tag(key: ByteArray, epoch: Long, nonce: ByteArray): ByteArray {
        require(key.size == KEY_BYTES) { "在线标签密钥 32 字节" }
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }
        return mac.doFinal(ByteBuffer.allocate(8).putLong(epoch).array() + nonce).copyOf(TAG_BYTES)
    }

    /** 容忍相邻时段（两台手机的时钟差）；常数时间比较。 */
    fun matches(key: ByteArray, nowMs: Long, nonce: ByteArray, tag: ByteArray): Boolean {
        if (tag.size != TAG_BYTES) return false
        val current = epoch(nowMs)
        return (-1L..1L).any { MessageDigest.isEqual(tag(key, current + it, nonce), tag) }
    }
}
