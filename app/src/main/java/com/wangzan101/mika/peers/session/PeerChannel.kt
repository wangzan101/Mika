package com.wangzan101.mika.peers.session

import com.wangzan101.mika.core.run.Channel
import com.wangzan101.mika.core.run.ChannelInputSink
import com.wangzan101.mika.core.run.ChannelPeer
import com.wangzan101.mika.core.run.Delivery
import com.wangzan101.mika.core.run.SendOutcome
import com.wangzan101.mika.peer.identity.IdentityId

/**
 * 好友会话作为任务服务的一个渠道：好友运行交给「用户」的内容（结果、提问、进度、通知）经这里发给好友。
 * 入站不走这里：好友的消息先进 agent 的队列，轮到时由 [PeerSessionHub] 交给任务服务。
 *
 * `ChannelPeer` 约定：`channelId = "peer"`、`peerId = 好友身份 ID`、`threadId = 会话对话编号`。
 */
class PeerChannel(private val hub: () -> PeerSessionHub?, private val online: (IdentityId) -> Boolean) : Channel {
    override val id: String = ID
    /** 好友不能替主人同意付款。 */
    override val confirms: Boolean = false

    override fun isAlive(peer: ChannelPeer): Boolean = online(IdentityId(peer.peerId))

    override fun start(sink: ChannelInputSink): AutoCloseable = AutoCloseable { }

    override suspend fun send(peer: ChannelPeer, delivery: Delivery): SendOutcome =
        hub()?.deliver(peer, delivery) ?: SendOutcome.Failed

    companion object {
        const val ID = "peer"
    }
}
