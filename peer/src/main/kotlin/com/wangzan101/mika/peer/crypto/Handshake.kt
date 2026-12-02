package com.wangzan101.mika.peer.crypto

import com.google.crypto.tink.subtle.X25519
import com.wangzan101.mika.peer.identity.PublicIdentity
import com.wangzan101.mika.peer.identity.Signer
import java.security.GeneralSecurityException
import java.security.InvalidKeyException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/*
 * 四条消息的认证握手（SIGMA 式，发起方先证明身份）。配对与日常连接共用，用途写在 M1 里：
 *
 *   M1 I→R  Hello1 { v, purpose, e_I, n_I, ctx? }
 *   M2 R→I  Hello2 { e_R, n_R }
 *           shared = X25519(临时私钥, 对方临时公钥)；th2 = SHA256(PROTOCOL ‖ M1 ‖ M2)（每段带长度）
 *           k_i ‖ k_r = HKDF(shared, salt = th2, "hs")
 *   M3 I→R  AuthI { AES-GCM(k_i, 零 nonce, aad = th2, ik_I ‖ Sign_I(label("I") ‖ th2)) }；th3 = SHA256(th2 ‖ M3)
 *           响应方验签，再问 [Responder] 的 acceptInitiator：不接受就直接断开、不发 M4——陌生人拿不到响应方的身份
 *   M4 R→I  AuthR { AES-GCM(k_r, 零 nonce, aad = th3, ik_R ‖ Sign_R(label("R") ‖ th3)) }；th4 = SHA256(th3 ‖ M4)
 *           发起方验签，再问 acceptResponder（日常连接：是不是想连的那位好友；NFC 配对：是不是碰到的那把公钥）
 *   会话密钥 = HKDF(shared, salt = th4, "app")，安全码 = HKDF(shared, th4, "sas")
 *
 * 状态机只处理帧字节，不碰 socket；收发、超时（整段 10 秒）与断开由 app 侧负责。每个握手密钥只加密一条消息，所以固定零 nonce 是安全的。
 */

/** 握手完成后的结果。会话密钥交给 [SecureChannel]；[sas] 只在配对时给用户比对；[connectionId] 是 th4 前 8 字节的十六进制，用于日志与审计。 */
class HandshakeResult(
    val peer: PublicIdentity,
    val purpose: Purpose,
    val sendKey: ByteArray,
    val recvKey: ByteArray,
    val sendDir: Byte,
    val recvDir: Byte,
    val sas: String,
    val connectionId: String,
) {
    fun channel(): SecureChannel = SecureChannel(sendKey, recvKey, sendDir, recvDir)
}

/** 发起方（拨号的一方）。按 [hello1] → [onHello2] → [onAuthR] 的顺序各调一次；任何一步失败抛 [HandshakeException]。 */
class Initiator(
    private val me: Signer,
    private val purpose: Purpose,
    /** NFC 配对时的 32 字节配对上下文；局域网配对与日常连接为 null。 */
    private val pairingCtx: ByteArray?,
    private val random: SecureRandom,
    /** 对方证明了它持有这把身份公钥之后，决定接不接受。 */
    private val acceptResponder: (PublicIdentity) -> Boolean,
) {
    private enum class Step { Start, SentHello1, SentAuthI, Done }

    private var step = Step.Start
    private val ephemeral = Ephemeral.generate(random)
    private lateinit var m1: ByteArray
    private lateinit var shared: ByteArray
    private lateinit var th3: ByteArray
    private lateinit var kR: ByteArray

    init {
        require(pairingCtx == null || pairingCtx.size == 32) { "配对上下文必须是 32 字节" }
    }

    fun hello1(): ByteArray {
        expect(Step.Start)
        val frame = HandshakeFrame.Hello1(
            v = VERSION,
            purpose = purpose,
            e = HandshakeCodec.b64(ephemeral.public),
            n = HandshakeCodec.b64(ByteArray(NONCE_BYTES).also(random::nextBytes)),
            ctx = pairingCtx?.let(HandshakeCodec::b64),
        )
        m1 = HandshakeCodec.encode(frame)
        step = Step.SentHello1
        return m1
    }

    fun onHello2(m2: ByteArray): ByteArray = guarded {
        expect(Step.SentHello1)
        val hello = HandshakeCodec.decode(m2) as? HandshakeFrame.Hello2 ?: throw HandshakeException(HandshakeException.MALFORMED)
        HandshakeCodec.bytes(hello.n, NONCE_BYTES)
        shared = ephemeral.agree(HandshakeCodec.bytes(hello.e, 32))
        val th2 = KeySchedule.transcript2(m1, m2)
        val (kI, kRr) = KeySchedule.handshake(shared, th2)
        kR = kRr
        val proof = me.publicKey + me.sign(KeySchedule.signatureLabel("I") + th2)
        val m3 = HandshakeCodec.encode(HandshakeFrame.AuthI(HandshakeCodec.b64(Box.seal(kI, th2, proof))))
        kI.fill(0)
        th3 = KeySchedule.extend(th2, m3)
        step = Step.SentAuthI
        m3
    }

    fun onAuthR(m4: ByteArray): HandshakeResult = guarded {
        expect(Step.SentAuthI)
        val auth = HandshakeCodec.decode(m4) as? HandshakeFrame.AuthR ?: throw HandshakeException(HandshakeException.MALFORMED)
        val peer = Box.openProof(kR, th3, HandshakeCodec.bytes(auth.box), KeySchedule.signatureLabel("R") + th3)
        kR.fill(0)
        if (!acceptResponder(peer)) throw HandshakeException(HandshakeException.REJECTED)
        val th4 = KeySchedule.extend(th3, m4)
        val (i2r, r2i) = KeySchedule.application(shared, th4)
        val result = HandshakeResult(peer, purpose, i2r, r2i, SecureChannel.I2R, SecureChannel.R2I, KeySchedule.sas(shared, th4), connectionId(th4))
        wipe()
        step = Step.Done
        result
    }

    private fun expect(s: Step) {
        if (step != s) throw HandshakeException(HandshakeException.STATE)
    }

    private inline fun <T> guarded(block: () -> T): T = try {
        block()
    } catch (e: HandshakeException) {
        wipe()
        throw e
    }

    private fun wipe() {
        ephemeral.wipe()
        if (::shared.isInitialized) shared.fill(0)
        if (::kR.isInitialized) kR.fill(0)
    }
}

/** 响应方（在局域网上监听、被拨号的一方）。按 [onHello1] → [onAuthI] 的顺序各调一次。 */
class Responder(
    private val me: Signer,
    private val random: SecureRandom,
    /**
     * 发起方已证明持有这把身份公钥；在亮明本方身份之前决定接不接受：
     * 日常连接查好友名单，配对查「本机是否正处在配对状态」以及配对上下文。
     */
    private val acceptInitiator: (Purpose, ByteArray?, PublicIdentity) -> Boolean,
) {
    private enum class Step { Start, SentHello2, Done }

    private var step = Step.Start
    private val ephemeral = Ephemeral.generate(random)
    private lateinit var purpose: Purpose
    private var ctx: ByteArray? = null
    private lateinit var shared: ByteArray
    private lateinit var th2: ByteArray
    private lateinit var kI: ByteArray
    private lateinit var kR: ByteArray

    fun onHello1(m1: ByteArray): ByteArray = guarded {
        expect(Step.Start)
        val hello = HandshakeCodec.decode(m1) as? HandshakeFrame.Hello1 ?: throw HandshakeException(HandshakeException.MALFORMED)
        if (hello.v != VERSION) throw HandshakeException(HandshakeException.VERSION)
        purpose = hello.purpose
        ctx = hello.ctx?.let { HandshakeCodec.bytes(it, 32) }
        HandshakeCodec.bytes(hello.n, NONCE_BYTES)
        val peerEphemeral = HandshakeCodec.bytes(hello.e, 32)
        val m2 = HandshakeCodec.encode(
            HandshakeFrame.Hello2(
                e = HandshakeCodec.b64(ephemeral.public),
                n = HandshakeCodec.b64(ByteArray(NONCE_BYTES).also(random::nextBytes)),
            ),
        )
        shared = ephemeral.agree(peerEphemeral)
        th2 = KeySchedule.transcript2(m1, m2)
        val (ki, kr) = KeySchedule.handshake(shared, th2)
        kI = ki
        kR = kr
        step = Step.SentHello2
        m2
    }

    /** 返回要发出的 M4 与握手结果；不接受发起方时抛 [HandshakeException]（调用方直接断开，不发任何东西）。 */
    fun onAuthI(m3: ByteArray): Pair<ByteArray, HandshakeResult> = guarded {
        expect(Step.SentHello2)
        val auth = HandshakeCodec.decode(m3) as? HandshakeFrame.AuthI ?: throw HandshakeException(HandshakeException.MALFORMED)
        val peer = Box.openProof(kI, th2, HandshakeCodec.bytes(auth.box), KeySchedule.signatureLabel("I") + th2)
        kI.fill(0)
        if (!acceptInitiator(purpose, ctx, peer)) throw HandshakeException(HandshakeException.REJECTED)
        val th3 = KeySchedule.extend(th2, m3)
        val proof = me.publicKey + me.sign(KeySchedule.signatureLabel("R") + th3)
        val m4 = HandshakeCodec.encode(HandshakeFrame.AuthR(HandshakeCodec.b64(Box.seal(kR, th3, proof))))
        val th4 = KeySchedule.extend(th3, m4)
        val (i2r, r2i) = KeySchedule.application(shared, th4)
        val result = HandshakeResult(peer, purpose, r2i, i2r, SecureChannel.R2I, SecureChannel.I2R, KeySchedule.sas(shared, th4), connectionId(th4))
        wipe()
        step = Step.Done
        m4 to result
    }

    private fun expect(s: Step) {
        if (step != s) throw HandshakeException(HandshakeException.STATE)
    }

    private inline fun <T> guarded(block: () -> T): T = try {
        block()
    } catch (e: HandshakeException) {
        wipe()
        throw e
    }

    private fun wipe() {
        ephemeral.wipe()
        if (::shared.isInitialized) shared.fill(0)
        if (::kI.isInitialized) kI.fill(0)
        if (::kR.isInitialized) kR.fill(0)
    }
}

internal const val VERSION = 1
internal const val NONCE_BYTES = 16

private fun connectionId(th4: ByteArray): String = th4.copyOf(8).joinToString("") { "%02x".format(it) }

/** X25519 临时密钥：每次连接新生成（前向保密），用完即清零。私钥取自注入的随机源，测试可复现。 */
internal class Ephemeral private constructor(private val sk: ByteArray) {
    val public: ByteArray = X25519.publicFromPrivate(sk)

    /** 对方的公钥是小阶点、算出全 0 等情况一律当密钥错误。 */
    fun agree(peer: ByteArray): ByteArray {
        val s = try {
            X25519.computeSharedSecret(sk, peer)
        } catch (_: InvalidKeyException) {
            throw HandshakeException(HandshakeException.BAD_KEY)
        }
        if (s.all { it == 0.toByte() }) throw HandshakeException(HandshakeException.BAD_KEY)
        return s
    }

    fun wipe() = sk.fill(0)

    companion object {
        fun generate(random: SecureRandom): Ephemeral {
            val sk = ByteArray(32).also(random::nextBytes)
            sk[0] = (sk[0].toInt() and 248).toByte()
            sk[31] = ((sk[31].toInt() and 127) or 64).toByte()
            return Ephemeral(sk)
        }
    }
}

/** 握手里的一次性 AEAD：AES-256-GCM，零 nonce，转录摘要作关联数据。 */
private object Box {
    private const val PROOF_BYTES = PublicIdentity.KEY_BYTES + PublicIdentity.SIGNATURE_BYTES

    fun seal(key: ByteArray, aad: ByteArray, plain: ByteArray): ByteArray = cipher(Cipher.ENCRYPT_MODE, key, aad).doFinal(plain)

    /** 解开 {身份公钥 ‖ 签名} 并验签；任何一步不对都是 [HandshakeException.AUTH_FAILED]。 */
    fun openProof(key: ByteArray, aad: ByteArray, box: ByteArray, signedMessage: ByteArray): PublicIdentity {
        val plain = try {
            cipher(Cipher.DECRYPT_MODE, key, aad).doFinal(box)
        } catch (_: GeneralSecurityException) {
            throw HandshakeException(HandshakeException.AUTH_FAILED)
        }
        if (plain.size != PROOF_BYTES) throw HandshakeException(HandshakeException.AUTH_FAILED)
        val peer = PublicIdentity(plain.copyOfRange(0, PublicIdentity.KEY_BYTES))
        if (!peer.verify(signedMessage, plain.copyOfRange(PublicIdentity.KEY_BYTES, PROOF_BYTES))) {
            throw HandshakeException(HandshakeException.AUTH_FAILED)
        }
        return peer
    }

    private fun cipher(mode: Int, key: ByteArray, aad: ByteArray): Cipher =
        Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, ByteArray(12)))
            updateAAD(aad)
        }
}
