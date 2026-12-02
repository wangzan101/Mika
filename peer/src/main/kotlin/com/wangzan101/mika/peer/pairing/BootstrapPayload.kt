package com.wangzan101.mika.peer.pairing

import java.io.ByteArrayOutputStream
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/** IPv4 地址按大端打包成 Int，便于比较网段。 */
data class LanEndpoint(val ip: Int, val prefix: Int, val port: Int) {
    init {
        require(prefix in 0..32) { "前缀长度 0–32" }
        require(port in 1..65535) { "端口 1–65535" }
    }

    fun host(): String = ipString(ip)

    fun sameSubnet(other: LanEndpoint): Boolean {
        val bits = minOf(prefix, other.prefix)
        val mask = if (bits == 0) 0 else (-1 shl (32 - bits))
        return (ip and mask) == (other.ip and mask)
    }
}

/** 系统临时热点的连接信息；口令由系统生成，只在 NFC 引导包里传一次。 */
data class HotspotInfo(val ssid: String, val passphrase: String, val wpa3: Boolean) {
    init {
        require(ssid.toByteArray(Charsets.UTF_8).size in 1..32) { "SSID 1–32 字节" }
        require(passphrase.toByteArray(Charsets.UTF_8).size in 8..63) { "口令 8–63 字节" }
    }
}

/** 开热点一方在热点网络上的地址与端口。 */
data class HotspotEndpoint(val ip: Int, val port: Int) {
    init {
        require(port in 1..65535)
    }

    fun host(): String = ipString(ip)
}

/**
 * NFC 碰一碰交换的引导包：`'M' 'K' 01` + TLV（类型 1 字节、长度 1 字节）。
 *
 * | 类型 | 内容 |
 * |---|---|
 * | 0x01 | 身份公钥 32 B（必填） |
 * | 0x02 | 配对随机数 16 B（必填） |
 * | 0x03 | 昵称 UTF-8 ≤ 48 B（按字符边界截断） |
 * | 0x04 | 局域网端点：IPv4 4 B + 前缀长度 1 B + 端口 2 B（可重复，≤ 3） |
 * | 0x05 | 热点：安全类型 1 B（0 = WPA2，1 = WPA3）+ SSID 长度 1 B + SSID + 口令长度 1 B + 口令 |
 * | 0x06 | 热点上本机端点：IPv4 4 B + 端口 2 B |
 * | 0x07 | 功能位 1 B |
 *
 * 未知类型跳过；缺必填、长度不符、总长超过 [MAX_BYTES] → [BootstrapException]。
 */
class BootstrapPayload(
    publicKey: ByteArray,
    nonce: ByteArray,
    val nickname: String? = null,
    val lan: List<LanEndpoint> = emptyList(),
    val hotspot: HotspotInfo? = null,
    val hotspotEndpoint: HotspotEndpoint? = null,
    val features: Int = 0,
) {
    private val key = publicKey.copyOf()
    private val random = nonce.copyOf()

    init {
        require(key.size == 32) { "身份公钥 32 字节" }
        require(random.size == 16) { "配对随机数 16 字节" }
        require(lan.size <= MAX_LAN) { "局域网端点最多 $MAX_LAN 个" }
        require(features in 0..255)
    }

    val publicKey: ByteArray get() = key.copyOf()
    val nonce: ByteArray get() = random.copyOf()

    fun encode(): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(MAGIC)
        out.tlv(T_KEY, key)
        out.tlv(T_NONCE, random)
        nickname?.let { truncateUtf8(it, MAX_NICKNAME) }?.takeIf { it.isNotEmpty() }?.let { out.tlv(T_NICKNAME, it) }
        lan.forEach { out.tlv(T_LAN, ipBytes(it.ip) + byteArrayOf(it.prefix.toByte()) + portBytes(it.port)) }
        hotspot?.let { h ->
            val ssid = h.ssid.toByteArray(Charsets.UTF_8)
            val pass = h.passphrase.toByteArray(Charsets.UTF_8)
            out.tlv(T_HOTSPOT, byteArrayOf(if (h.wpa3) 1 else 0, ssid.size.toByte()) + ssid + byteArrayOf(pass.size.toByte()) + pass)
        }
        hotspotEndpoint?.let { out.tlv(T_HOTSPOT_ENDPOINT, ipBytes(it.ip) + portBytes(it.port)) }
        if (features != 0) out.tlv(T_FEATURES, byteArrayOf(features.toByte()))
        val bytes = out.toByteArray()
        check(bytes.size <= MAX_BYTES) { "引导包超长" }
        return bytes
    }

    companion object {
        const val MAX_BYTES = 512
        const val MAX_NICKNAME = 48
        const val MAX_LAN = 3

        private val MAGIC = byteArrayOf('M'.code.toByte(), 'K'.code.toByte(), 1)
        private const val T_KEY = 0x01
        private const val T_NONCE = 0x02
        private const val T_NICKNAME = 0x03
        private const val T_LAN = 0x04
        private const val T_HOTSPOT = 0x05
        private const val T_HOTSPOT_ENDPOINT = 0x06
        private const val T_FEATURES = 0x07

        fun decode(bytes: ByteArray): BootstrapPayload {
            fun bad(): Nothing = throw BootstrapException()
            if (bytes.size > MAX_BYTES || bytes.size < MAGIC.size || !bytes.copyOf(MAGIC.size).contentEquals(MAGIC)) bad()
            var key: ByteArray? = null
            var nonce: ByteArray? = null
            var nickname: String? = null
            val lan = mutableListOf<LanEndpoint>()
            var hotspot: HotspotInfo? = null
            var endpoint: HotspotEndpoint? = null
            var features = 0
            var i = MAGIC.size
            while (i < bytes.size) {
                if (i + 2 > bytes.size) bad()
                val type = bytes[i].toInt() and 0xff
                val len = bytes[i + 1].toInt() and 0xff
                val start = i + 2
                if (start + len > bytes.size) bad()
                val v = bytes.copyOfRange(start, start + len)
                try {
                    when (type) {
                        T_KEY -> { if (len != 32) bad(); key = v }
                        T_NONCE -> { if (len != 16) bad(); nonce = v }
                        T_NICKNAME -> { if (len > MAX_NICKNAME) bad(); nickname = strictUtf8(v) ?: bad() }
                        T_LAN -> {
                            if (len != 7 || lan.size >= MAX_LAN) bad()
                            lan += LanEndpoint(ipOf(v, 0), v[4].toInt() and 0xff, portOf(v, 5))
                        }
                        T_HOTSPOT -> {
                            if (len < 3) bad()
                            val ssidLen = v[1].toInt() and 0xff
                            if (2 + ssidLen + 1 > len) bad()
                            val passLen = v[2 + ssidLen].toInt() and 0xff
                            if (2 + ssidLen + 1 + passLen != len) bad()
                            val ssid = strictUtf8(v.copyOfRange(2, 2 + ssidLen)) ?: bad()
                            val pass = strictUtf8(v.copyOfRange(3 + ssidLen, 3 + ssidLen + passLen)) ?: bad()
                            hotspot = HotspotInfo(ssid, pass, wpa3 = v[0].toInt() == 1)
                        }
                        T_HOTSPOT_ENDPOINT -> { if (len != 6) bad(); endpoint = HotspotEndpoint(ipOf(v, 0), portOf(v, 4)) }
                        T_FEATURES -> { if (len != 1) bad(); features = v[0].toInt() and 0xff }
                        else -> Unit   // 未知类型：新版本加的字段，跳过
                    }
                } catch (_: IllegalArgumentException) {
                    bad()
                }
                i = start + len
            }
            return BootstrapPayload(key ?: bad(), nonce ?: bad(), nickname, lan, hotspot, endpoint, features)
        }

        /** 按字符边界截断到不超过 [maxBytes] 字节的 UTF-8。 */
        fun truncateUtf8(text: String, maxBytes: Int): ByteArray {
            val out = ByteArrayOutputStream()
            var i = 0
            while (i < text.length) {
                val cp = text.codePointAt(i)
                val bytes = String(Character.toChars(cp)).toByteArray(Charsets.UTF_8)
                if (out.size() + bytes.size > maxBytes) break
                out.write(bytes)
                i += Character.charCount(cp)
            }
            return out.toByteArray()
        }

        private fun strictUtf8(bytes: ByteArray): String? = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(java.nio.ByteBuffer.wrap(bytes)).toString()
        } catch (_: CharacterCodingException) {
            null
        }

        private fun ByteArrayOutputStream.tlv(type: Int, value: ByteArray) {
            require(value.size <= 255)
            write(type)
            write(value.size)
            write(value)
        }

        private fun ipBytes(ip: Int) = byteArrayOf((ip ushr 24).toByte(), (ip ushr 16).toByte(), (ip ushr 8).toByte(), ip.toByte())
        private fun portBytes(port: Int) = byteArrayOf((port ushr 8).toByte(), port.toByte())
        private fun ipOf(v: ByteArray, at: Int) =
            ((v[at].toInt() and 0xff) shl 24) or ((v[at + 1].toInt() and 0xff) shl 16) or ((v[at + 2].toInt() and 0xff) shl 8) or (v[at + 3].toInt() and 0xff)
        private fun portOf(v: ByteArray, at: Int) = ((v[at].toInt() and 0xff) shl 8) or (v[at + 1].toInt() and 0xff)
    }
}

class BootstrapException : Exception("bad bootstrap payload")

internal fun ipString(ip: Int): String = "${ip ushr 24 and 0xff}.${ip ushr 16 and 0xff}.${ip ushr 8 and 0xff}.${ip and 0xff}"

/** "192.168.1.5" → 打包的 Int；不是点分十进制 IPv4 时返回 null。 */
fun parseIpv4(text: String): Int? {
    val parts = text.split('.')
    if (parts.size != 4) return null
    var ip = 0
    for (p in parts) {
        val n = p.toIntOrNull() ?: return null
        if (n !in 0..255 || p.length > 3) return null
        ip = (ip shl 8) or n
    }
    return ip
}
