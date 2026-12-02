package com.wangzan101.mika.peer.crypto

import com.wangzan101.mika.peer.identity.Identity
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * 固定种子与固定随机数 → 四条帧字节、两把会话密钥、安全码、连接编号与 `handshake-v1.json` 完全一致。
 * 改动协议（帧格式、标签、派生方式）必须同时改版本号并重新生成向量：
 * `MIKA_WRITE_VECTORS=1 ./gradlew :peer:test --tests '*HandshakeVectorTest'`。
 */
class HandshakeVectorTest {
    @Serializable
    data class Vector(
        val m1: String,
        val m2: String,
        val m3: String,
        val m4: String,
        val i2r: String,
        val r2i: String,
        val sas: String,
        val connectionId: String,
    )

    /** 确定性的「随机数」：SHA-256(标签 ‖ 计数器) 串起来。只用于测试向量。 */
    private class FixedRandom(private val label: String) : SecureRandom() {
        private var counter = 0
        override fun nextBytes(bytes: ByteArray) {
            var filled = 0
            while (filled < bytes.size) {
                val block = MessageDigest.getInstance("SHA-256").digest("$label/${counter++}".toByteArray())
                val n = minOf(block.size, bytes.size - filled)
                System.arraycopy(block, 0, bytes, filled, n)
                filled += n
            }
        }
    }

    private fun compute(): Vector {
        val alice = Identity.fromSecret(byteArrayOf(1) + ByteArray(32) { it.toByte() })
        val bob = Identity.fromSecret(byteArrayOf(1) + ByteArray(32) { (0x80 + it).toByte() })
        val i = Initiator(alice, Purpose.PAIR, ByteArray(32) { 0x42 }, FixedRandom("initiator")) { true }
        val r = Responder(bob, FixedRandom("responder")) { _, _, _ -> true }
        val m1 = i.hello1()
        val m2 = r.onHello1(m1)
        val m3 = i.onHello2(m2)
        val (m4, rResult) = r.onAuthI(m3)
        val iResult = i.onAuthR(m4)
        check(iResult.sas == rResult.sas)
        return Vector(
            m1 = m1.toString(Charsets.UTF_8),
            m2 = m2.toString(Charsets.UTF_8),
            m3 = m3.toString(Charsets.UTF_8),
            m4 = m4.toString(Charsets.UTF_8),
            i2r = hex(iResult.sendKey),
            r2i = hex(iResult.recvKey),
            sas = iResult.sas,
            connectionId = iResult.connectionId,
        )
    }

    private val json = Json { prettyPrint = true }

    @Test
    fun `协议输出与向量逐字节一致`() {
        val actual = compute()
        // Gradle 跑测试时工作目录是模块目录；直接读源码里的向量文件（新生成的也能马上读到）
        val file = File("src/test/resources/handshake-v1.json")
        if (System.getenv("MIKA_WRITE_VECTORS") == "1") {
            file.parentFile.mkdirs()
            file.writeText(json.encodeToString(Vector.serializer(), actual) + "\n")
        }
        check(file.exists()) { "缺少 ${file.path}；用 MIKA_WRITE_VECTORS=1 生成" }
        assertEquals(json.decodeFromString(Vector.serializer(), file.readText()), actual)
    }

    @Test
    fun `同样的输入算两遍结果相同`() {
        assertEquals(compute(), compute())
    }

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
}
