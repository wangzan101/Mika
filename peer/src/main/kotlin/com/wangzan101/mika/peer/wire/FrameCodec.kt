package com.wangzan101.mika.peer.wire

import com.wangzan101.mika.peer.crypto.SecureChannel
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer

/**
 * 链路上的帧：4 字节大端长度 ‖ 内容。握手阶段内容是明文 JSON，之后是 [SecureChannel] 的密文。
 * 读的时候先核对长度上限再分配缓冲，恶意的长度字段吃不掉内存。
 */
object FrameCodec {
    /** 加密帧的上限：1 MiB 明文 + 16 字节认证标签。 */
    const val MAX_FRAME = SecureChannel.MAX_PLAIN + SecureChannel.TAG

    /** 长度前缀与内容一次写出，再 flush。 */
    fun write(out: OutputStream, payload: ByteArray) {
        require(payload.size <= MAX_FRAME) { "帧太大" }
        out.write(ByteBuffer.allocate(4 + payload.size).putInt(payload.size).put(payload).array())
        out.flush()
    }

    /**
     * 读一帧。对端正常关闭（帧边界上 EOF）抛 [EOFException]；长度超过 [max] 抛 [FrameTooLarge]；
     * 帧读到一半断开同样是 [EOFException]。
     */
    fun read(input: InputStream, max: Int = MAX_FRAME): ByteArray {
        val data = if (input is DataInputStream) input else DataInputStream(input)
        val length = data.readInt()
        if (length < 0 || length > max) throw FrameTooLarge(length)
        val payload = ByteArray(length)
        data.readFully(payload)
        return payload
    }
}

class FrameTooLarge(val length: Int) : IOException("frame too large: $length")
