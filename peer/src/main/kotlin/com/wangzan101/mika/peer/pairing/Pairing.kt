package com.wangzan101.mika.peer.pairing

import com.wangzan101.mika.peer.crypto.KeySchedule
import java.security.MessageDigest

/**
 * 配对上下文：`SHA256("mika-peer/1 pair" ‖ min(A, B) ‖ max(A, B))`，A、B 各是「身份公钥 ‖ 配对随机数」48 字节，
 * 按无符号字节序比较。两端各自算出同一个值；NFC 配对时发起方把它放进握手 M1，响应方核对——
 * 证明这条连接属于刚才那次碰一碰。
 */
object PairingContext {
    fun of(a: BootstrapPayload, b: BootstrapPayload): ByteArray {
        val x = a.publicKey + a.nonce
        val y = b.publicKey + b.nonce
        val (lo, hi) = if (compareUnsigned(x, y) <= 0) x to y else y to x
        return MessageDigest.getInstance("SHA-256").run {
            update("${KeySchedule.PROTOCOL} pair".toByteArray(Charsets.US_ASCII))
            update(lo)
            update(hi)
            digest()
        }
    }
}

/** 碰一碰之后用什么传输建连接。两端用同样的两份引导包算出互补的结论。 */
sealed interface TransportPlan {
    /** 同一局域网：本方当服务端（等对方连进来）或客户端（连 [connectTo]）。 */
    data class Lan(val server: Boolean, val connectTo: LanEndpoint?) : TransportPlan

    /** 连入对方开的临时热点，再连它在热点上的端点。 */
    data class JoinHotspot(val hotspot: HotspotInfo, val endpoint: HotspotEndpoint) : TransportPlan

    /** 本方开着热点，等对方连入。 */
    data object HostHotspot : TransportPlan

    /** 没有共同网络、也没人开热点：提示一方开热点后再碰一次。 */
    data object NeedHotspot : TransportPlan
}

object TransportChoice {
    /**
     * 1. 有同网段的局域网端点 → [TransportPlan.Lan]，身份公钥（无符号字节序）较小的一方当服务端；
     * 2. 两边都带热点 → 公钥较小的一方开热点、另一方连入；只有一边带 → 带的一方开、另一方连入；
     * 3. 都没有 → [TransportPlan.NeedHotspot]。
     */
    fun choose(me: BootstrapPayload, peer: BootstrapPayload): TransportPlan {
        val iAmSmaller = compareUnsigned(me.publicKey, peer.publicKey) < 0
        val shared = me.lan.firstNotNullOfOrNull { mine -> peer.lan.firstOrNull { it.sameSubnet(mine) }?.let { mine to it } }
        if (shared != null) {
            return if (iAmSmaller) TransportPlan.Lan(server = true, connectTo = null) else TransportPlan.Lan(server = false, connectTo = shared.second)
        }
        val peerHosts = peer.hotspot != null && peer.hotspotEndpoint != null
        val iHost = me.hotspot != null && me.hotspotEndpoint != null
        return when {
            peerHosts && iHost -> if (iAmSmaller) TransportPlan.HostHotspot else TransportPlan.JoinHotspot(peer.hotspot!!, peer.hotspotEndpoint!!)
            peerHosts -> TransportPlan.JoinHotspot(peer.hotspot!!, peer.hotspotEndpoint!!)
            iHost -> TransportPlan.HostHotspot
            else -> TransportPlan.NeedHotspot
        }
    }
}

internal fun compareUnsigned(a: ByteArray, b: ByteArray): Int {
    for (i in 0 until minOf(a.size, b.size)) {
        val c = (a[i].toInt() and 0xff) - (b[i].toInt() and 0xff)
        if (c != 0) return c
    }
    return a.size - b.size
}
