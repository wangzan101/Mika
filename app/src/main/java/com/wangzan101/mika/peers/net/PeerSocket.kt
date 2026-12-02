package com.wangzan101.mika.peers.net

import com.wangzan101.mika.peer.crypto.HandshakeCodec
import com.wangzan101.mika.peer.crypto.HandshakeResult
import com.wangzan101.mika.peer.crypto.Initiator
import com.wangzan101.mika.peer.crypto.Responder
import com.wangzan101.mika.peer.wire.FrameCodec
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import javax.net.SocketFactory

/**
 * 一条 TCP 连接与它的读写流。握手与之后的链路共用同一对缓冲流——握手读到的缓冲里若已经有对方的第一帧密文，不会丢。
 */
class PeerSocket(val socket: Socket) : Closeable {
    private val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
    private val output = BufferedOutputStream(socket.getOutputStream())

    val remoteAddress: InetAddress? get() = socket.inetAddress

    /** 读一帧。[deadlineMs] 不为 null 时按剩余时间设读超时，过了截止时间抛 [SocketTimeoutException]。 */
    fun readFrame(max: Int, deadlineMs: Long? = null, now: () -> Long = System::currentTimeMillis): ByteArray {
        if (deadlineMs != null) {
            val remaining = deadlineMs - now()
            if (remaining <= 0) throw SocketTimeoutException("handshake deadline")
            socket.soTimeout = remaining.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        }
        return FrameCodec.read(input, max)
    }

    fun writeFrame(payload: ByteArray) = FrameCodec.write(output, payload)

    override fun close() {
        runCatching { socket.close() }
    }

    companion object {
        const val CONNECT_TIMEOUT_MS = 5_000

        /** 拨号。走临时热点时传那个网络的 [SocketFactory]，只在它上面建连接、不改默认网络。 */
        fun connect(host: InetAddress, port: Int, factory: SocketFactory? = null, timeoutMs: Int = CONNECT_TIMEOUT_MS): PeerSocket {
            val s = factory?.createSocket() ?: Socket()
            try {
                s.tcpNoDelay = true
                s.connect(InetSocketAddress(host, port), timeoutMs)
            } catch (e: Exception) {
                runCatching { s.close() }
                throw e
            }
            return PeerSocket(s)
        }
    }
}

/**
 * 在一条连接上跑握手：整段有截止时间（默认 10 秒），任何失败都由调用方直接关连接、不回说明。
 * 成功后把读超时改回 0（之后靠心跳判活）。
 */
object HandshakeIo {
    const val TIMEOUT_MS = 10_000L

    fun initiate(ps: PeerSocket, initiator: Initiator, timeoutMs: Long = TIMEOUT_MS, now: () -> Long = System::currentTimeMillis): HandshakeResult {
        val deadline = now() + timeoutMs
        ps.writeFrame(initiator.hello1())
        ps.writeFrame(initiator.onHello2(ps.readFrame(HandshakeCodec.MAX_FRAME, deadline, now)))
        val result = initiator.onAuthR(ps.readFrame(HandshakeCodec.MAX_FRAME, deadline, now))
        ps.socket.soTimeout = 0
        return result
    }

    fun respond(ps: PeerSocket, responder: Responder, timeoutMs: Long = TIMEOUT_MS, now: () -> Long = System::currentTimeMillis): HandshakeResult {
        val deadline = now() + timeoutMs
        ps.writeFrame(responder.onHello1(ps.readFrame(HandshakeCodec.MAX_FRAME, deadline, now)))
        val (m4, result) = responder.onAuthI(ps.readFrame(HandshakeCodec.MAX_FRAME, deadline, now))
        ps.writeFrame(m4)
        ps.socket.soTimeout = 0
        return result
    }
}
