package com.wangzan101.mika.peer.pairing

import java.io.ByteArrayOutputStream

/**
 * NFC 碰一碰的 APDU 交换：一方 HCE 卡模拟（[Card]），一方 Reader Mode（[Reader]），一次触碰里双向交换引导包。
 *
 * | 指令 | APDU | 应答 |
 * |---|---|---|
 * | SELECT | `00 A4 04 00 07 <AID> 00` | `01`（协议版本）`90 00` |
 * | PUT（读方写入自己的包） | `80 10 <序号> <01=最后一块> <Lc> <≤200 字节>` | `90 00`；序号不对 `6A 86` |
 * | GET（读方取卡方的包） | `80 20 <序号> 00 00` | `<01=最后一块> <≤200 字节> 90 00` |
 * | 其它 | — | `6D 00`；不在加好友页（没有卡方会话）`6A 82` |
 *
 * 两个状态机都是纯内存对象，JVM 单测里直接对接。
 */
object ApduProtocol {
    /** 专有 AID：F0 + "MIKAP1"。 */
    val AID: ByteArray = byteArrayOf(0xF0.toByte(), 0x4D, 0x49, 0x4B, 0x41, 0x50, 0x31)
    const val VERSION: Byte = 1
    const val CHUNK = 200
    /** 收到的包累计上限（引导包本身 ≤ 512 字节）。 */
    const val MAX_INCOMING = 1024

    val SW_OK = byteArrayOf(0x90.toByte(), 0x00)
    val SW_NOT_FOUND = byteArrayOf(0x6A, 0x82.toByte())
    val SW_WRONG_P1P2 = byteArrayOf(0x6A, 0x86.toByte())
    val SW_INS_NOT_SUPPORTED = byteArrayOf(0x6D, 0x00)
    val SW_WRONG_LENGTH = byteArrayOf(0x67, 0x00)
    val SW_CONDITIONS = byteArrayOf(0x69, 0x85.toByte())

    private const val CLA_ISO: Byte = 0x00
    private const val CLA_PROP: Byte = 0x80.toByte()
    private const val INS_SELECT: Byte = 0xA4.toByte()
    private const val INS_PUT: Byte = 0x10
    private const val INS_GET: Byte = 0x20

    fun selectApdu(): ByteArray = byteArrayOf(CLA_ISO, INS_SELECT, 0x04, 0x00, AID.size.toByte()) + AID + byteArrayOf(0x00)

    /** 卡方：SELECT 清空状态；PUT 按序累积，最后一块到齐即回调 [onPeerPayload]；GET 按序号给本方的块。 */
    class Card(private val myPayload: ByteArray, private val onPeerPayload: (ByteArray) -> Unit) {
        private var selected = false
        private val incoming = ByteArrayOutputStream()
        private var nextPut = 0
        private var received = false

        @Synchronized
        fun handle(apdu: ByteArray): ByteArray {
            if (apdu.size < 4) return SW_WRONG_LENGTH
            val cla = apdu[0]
            val ins = apdu[1]
            return when {
                cla == CLA_ISO && ins == INS_SELECT -> select(apdu)
                !selected -> SW_CONDITIONS
                cla == CLA_PROP && ins == INS_PUT -> put(apdu)
                cla == CLA_PROP && ins == INS_GET -> get(apdu)
                else -> SW_INS_NOT_SUPPORTED
            }
        }

        @Synchronized
        fun reset() {
            selected = false
            incoming.reset()
            nextPut = 0
            received = false
        }

        private fun select(apdu: ByteArray): ByteArray {
            if (apdu.size < 5 + AID.size || apdu[4].toInt() != AID.size || !apdu.copyOfRange(5, 5 + AID.size).contentEquals(AID)) {
                return SW_NOT_FOUND
            }
            reset()
            selected = true
            return byteArrayOf(VERSION) + SW_OK
        }

        private fun put(apdu: ByteArray): ByteArray {
            if (apdu.size < 5) return SW_WRONG_LENGTH
            val seq = apdu[2].toInt() and 0xff
            val last = apdu[3].toInt() == 1
            val lc = apdu[4].toInt() and 0xff
            if (apdu.size != 5 + lc || lc > CHUNK) return SW_WRONG_LENGTH
            if (seq != nextPut || received) return SW_WRONG_P1P2
            if (incoming.size() + lc > MAX_INCOMING) return SW_WRONG_LENGTH
            incoming.write(apdu, 5, lc)
            nextPut++
            if (last) {
                received = true
                onPeerPayload(incoming.toByteArray())
            }
            return SW_OK
        }

        private fun get(apdu: ByteArray): ByteArray {
            val seq = apdu[2].toInt() and 0xff
            val chunks = chunks(myPayload)
            if (seq >= chunks.size) return SW_WRONG_P1P2
            val last: Byte = if (seq == chunks.size - 1) 1 else 0
            return byteArrayOf(last) + chunks[seq] + SW_OK
        }
    }

    /** 读方：SELECT → 逐块 PUT 本方的包 → 逐块 GET 对方的包，返回对方的包。任何异常应答抛 [ApduException]。 */
    class Reader(private val myPayload: ByteArray) {
        fun exchange(transceive: (ByteArray) -> ByteArray): ByteArray {
            val selected = transceive(selectApdu())
            if (!ok(selected) || selected.size != 3 || selected[0] != VERSION) throw ApduException("select")
            val outgoing = chunks(myPayload)
            outgoing.forEachIndexed { seq, chunk ->
                val last: Byte = if (seq == outgoing.size - 1) 1 else 0
                val r = transceive(byteArrayOf(CLA_PROP, INS_PUT, seq.toByte(), last, chunk.size.toByte()) + chunk)
                if (!r.contentEquals(SW_OK)) throw ApduException("put")
            }
            val peer = ByteArrayOutputStream()
            var seq = 0
            while (true) {
                val r = transceive(byteArrayOf(CLA_PROP, INS_GET, seq.toByte(), 0x00, 0x00))
                if (!ok(r) || r.size < 3) throw ApduException("get")
                peer.write(r, 1, r.size - 3)
                if (peer.size() > MAX_INCOMING) throw ApduException("too_long")
                if (r[0].toInt() == 1) break
                if (++seq > 255) throw ApduException("too_many_chunks")
            }
            return peer.toByteArray()
        }

        private fun ok(r: ByteArray) = r.size >= 2 && r[r.size - 2] == SW_OK[0] && r[r.size - 1] == SW_OK[1]
    }

    internal fun chunks(payload: ByteArray): List<ByteArray> =
        if (payload.isEmpty()) listOf(ByteArray(0)) else (payload.indices step CHUNK).map { payload.copyOfRange(it, minOf(it + CHUNK, payload.size)) }
}

class ApduException(step: String) : Exception("apdu exchange failed at $step")
