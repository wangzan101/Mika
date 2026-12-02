package com.wangzan101.mika.peers.pairing

import com.wangzan101.mika.peer.agent.AgentId
import com.wangzan101.mika.peer.agent.AgentProfile
import com.wangzan101.mika.peer.contact.AgentRef
import com.wangzan101.mika.peer.contact.Contact
import com.wangzan101.mika.peer.identity.PublicIdentity
import com.wangzan101.mika.peer.presence.PresenceTag
import com.wangzan101.mika.peer.wire.Card
import com.wangzan101.mika.peer.wire.CardAgent
import com.wangzan101.mika.peer.wire.Features
import com.wangzan101.mika.peers.PeerText
import java.util.Base64

/** 名片的生成与读取。名片只含公开内容；身份 ID 与公钥一律来自握手（已验证），不来自名片本身。 */
object Cards {
    const val MAX_AGENTS = 20
    const val MAX_CAPS = 16
    const val MAX_TAG = 32
    const val MAX_ID = 64

    private val b64 = Base64.getUrlEncoder().withoutPadding()

    /** 本机的名片：昵称、各 agent 的名字 / 人格简介 / 能力标签、在线标签密钥、功能声明。没有提示词、模型与 Key。 */
    fun mine(nickname: String, agents: List<AgentProfile>, presenceKey: ByteArray): Card = Card(
        name = nickname,
        agents = agents.map { CardAgent(it.agentId.value, it.displayName, it.persona, it.capabilities) },
        presenceKey = b64.encodeToString(presenceKey),
        features = Features.CURRENT,
    )

    /**
     * 收到的名片 → 联系人。文字一律清洗（[PeerText]）；名字清洗后为空的 agent 丢弃；条目数、标签长度有上限；
     * 在线标签密钥不是 32 字节就当没有。已是好友时保留原来的添加时间与备注。
     */
    fun toContact(peer: PublicIdentity, card: Card, nowMillis: Long, pairedVia: String?, existing: Contact?): Contact = Contact(
        identityId = peer.id,
        displayName = PeerText.clean(card.name, PeerText.MAX_NAME).ifBlank { peer.id.short() },
        note = existing?.note,
        publicKey = peer.encoded(),
        verifiedAtMillis = if (pairedVia != null) nowMillis else existing?.verifiedAtMillis,
        pairedVia = pairedVia ?: existing?.pairedVia,
        presenceKey = presenceKey(card.presenceKey) ?: existing?.presenceKey,
        agents = agents(card),
        addedAtMillis = existing?.addedAtMillis ?: nowMillis,
    )

    fun agents(card: Card): List<AgentRef> = card.agents.asSequence()
        .mapNotNull { a ->
            val name = PeerText.clean(a.name, PeerText.MAX_NAME)
            val id = a.id.trim()
            if (name.isBlank() || id.isBlank() || id.length > MAX_ID) return@mapNotNull null
            AgentRef(
                agentId = AgentId(id),
                displayName = name,
                persona = PeerText.clean(a.persona, PeerText.MAX_PERSONA),
                capabilities = a.caps.map { it.trim() }.filter { it.isNotEmpty() && it.length <= MAX_TAG }.distinct().take(MAX_CAPS),
            )
        }
        .distinctBy { it.agentId }
        .take(MAX_AGENTS)
        .toList()

    private fun presenceKey(text: String): String? = runCatching { Base64.getUrlDecoder().decode(text) }.getOrNull()
        ?.takeIf { it.size == PresenceTag.KEY_BYTES }
        ?.let { b64.encodeToString(it) }
}
