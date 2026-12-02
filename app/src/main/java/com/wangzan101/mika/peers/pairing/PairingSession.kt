package com.wangzan101.mika.peers.pairing

import com.wangzan101.mika.peer.contact.Contact
import com.wangzan101.mika.peer.identity.PublicIdentity
import com.wangzan101.mika.peer.wire.Bye
import com.wangzan101.mika.peer.wire.Card
import com.wangzan101.mika.peer.wire.Envelope
import com.wangzan101.mika.peer.wire.MessageTypes
import com.wangzan101.mika.peer.wire.Nack
import com.wangzan101.mika.peer.wire.PairConfirm
import com.wangzan101.mika.peer.wire.WireException
import com.wangzan101.mika.peer.wire.WireJson
import com.wangzan101.mika.peers.PeerText
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** 配对用的那条临时链路（握手 `purpose = PAIR`）；不登记为好友链路。 */
fun interface PairingLink {
    suspend fun send(e: Envelope)
}

/**
 * 一次配对在握手完成之后的流程：两边显示同一个 6 位安全码 → 用户口头比对后各自点「一致」→
 * 收齐两边的「一致」才交换名片 → 收到对方名片即存为好友。任一方点「不一致」、对方断开、60 秒没比对完 → 作废。
 *
 * 安全码不同说明中间有人：局域网配对没有带外公钥，**必须**靠这一步发现中间人。
 *
 * 这里只管状态与收发，不关链路：进入终态（[State.Done] / [State.Failed]）后由调用方稍等片刻
 * （[CLOSE_GRACE_MS]）再关——立刻关的话，本机接收缓冲里没读的回应会让关闭变成 RST，
 * 对端可能丢掉还在路上的名片，出现一边存了好友、一边失败。
 */
class PairingSession(
    private val peer: PublicIdentity,
    sas: String,
    /** 握手前从发现信息或 NFC 引导包里看到的对方昵称（只作提示，已清洗）。 */
    peerHint: String?,
    /** `nfc` / `lan`，记在联系人上。 */
    private val via: String,
    private val link: PairingLink,
    private val myCard: () -> Card,
    private val contacts: () -> List<Contact>,
    private val save: (Contact) -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    enum class Failure { Mismatch, PeerRejected, Timeout, LinkLost, SaveFailed }

    sealed interface State {
        /**
         * 等用户比对安全码。[sameNameWarning]：已有同名但身份不同的好友（多半是对方重装了 Mika），
         * 「一致」要二次确认；[waitingPeer]：本方已点「一致」，等对方。
         */
        data class Confirm(
            val sas: String,
            val peerName: String?,
            val peerShortId: String,
            val sameNameWarning: Boolean,
            val waitingPeer: Boolean,
        ) : State

        data class Done(val contact: Contact) : State
        data class Failed(val reason: Failure) : State
    }

    private val lock = Mutex()
    private var localOk = false
    private var peerOk = false
    private var cardSent = false
    private var received: Contact? = null

    private val hint = peerHint?.let { PeerText.clean(it, PeerText.MAX_NAME) }?.takeIf { it.isNotBlank() }

    private val _state = MutableStateFlow<State>(
        State.Confirm(
            sas = sas,
            peerName = hint,
            peerShortId = peer.id.short(),
            sameNameWarning = hint != null && contacts().any { it.displayName == hint && it.identityId != peer.id },
            waitingPeer = false,
        ),
    )
    val state: StateFlow<State> = _state.asStateFlow()

    /** 用户点了「一致」（true）或「不一致」（false）。 */
    suspend fun confirm(ok: Boolean) = lock.withLock {
        val current = _state.value as? State.Confirm ?: return@withLock
        if (localOk) return@withLock
        runCatching { link.send(WireJson.envelope(MessageTypes.PAIR_CONFIRM, PairConfirm.serializer(), PairConfirm(ok))) }
        if (!ok) {
            fail(Failure.Mismatch)
            return@withLock
        }
        localOk = true
        _state.value = current.copy(waitingPeer = true)
        advance()
    }

    /** 配对链路上收到的消息。不属于配对流程的类型回 nack（由链路负责）。 */
    suspend fun onMessage(e: Envelope) = lock.withLock {
        if (_state.value !is State.Confirm) return@withLock
        when (e.t) {
            MessageTypes.PAIR_CONFIRM -> {
                val ok = WireJson.body(e, PairConfirm.serializer()).ok
                if (!ok) fail(Failure.PeerRejected) else {
                    peerOk = true
                    advance()
                }
            }
            MessageTypes.CARD -> {
                // 对方只会在收齐两边的「一致」之后发名片；之前到的不认
                if (!(localOk && peerOk)) return@withLock
                val card = WireJson.body(e, Card.serializer())
                received = Cards.toContact(peer, card, clock(), via, contacts().firstOrNull { it.identityId == peer.id })
                advance()
            }
            MessageTypes.BYE -> fail(Failure.PeerRejected)
            else -> throw WireException(Nack.UNSUPPORTED)
        }
    }

    /** 链路断了。 */
    suspend fun onLinkClosed() = lock.withLock {
        if (_state.value is State.Confirm) fail(Failure.LinkLost)
    }

    /** 60 秒还没比对完（由调用方计时）。 */
    suspend fun onTimeout() = lock.withLock {
        if (_state.value is State.Confirm) {
            runCatching { link.send(WireJson.envelope(MessageTypes.BYE, Bye.serializer(), Bye("timeout"))) }
            fail(Failure.Timeout)
        }
    }

    private suspend fun advance() {
        if (localOk && peerOk && !cardSent) {
            cardSent = true
            runCatching { link.send(WireJson.envelope(MessageTypes.CARD, Card.serializer(), myCard())) }
        }
        val contact = received ?: return
        if (!cardSent) return
        val saved = runCatching { save(contact) }.isSuccess
        if (!saved) {
            fail(Failure.SaveFailed)
            return
        }
        _state.value = State.Done(contact)
    }

    private fun fail(reason: Failure) {
        _state.value = State.Failed(reason)
    }

    companion object {
        const val CONFIRM_TIMEOUT_MS = 60_000L
        const val CLOSE_GRACE_MS = 2_000L
    }
}
