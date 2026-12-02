package com.wangzan101.mika.peers.pairing

import com.wangzan101.mika.peer.agent.AgentId
import com.wangzan101.mika.peer.agent.AgentProfile
import com.wangzan101.mika.peer.agent.CapabilityTags
import com.wangzan101.mika.peer.contact.Contact
import com.wangzan101.mika.peer.identity.Identity
import com.wangzan101.mika.peer.wire.Card
import com.wangzan101.mika.peer.wire.CardAgent
import com.wangzan101.mika.peer.wire.Envelope
import com.wangzan101.mika.peer.wire.MessageTypes
import com.wangzan101.mika.peer.wire.WireJson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class PairingSessionTest {
    private val alice = Identity.generate()
    private val bob = Identity.generate()
    private val key = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32) { 3 })

    private class Side(val saved: MutableList<Contact> = mutableListOf(), val existing: MutableList<Contact> = mutableListOf()) {
        lateinit var session: PairingSession
        val outbox = Channel<Envelope>(Channel.UNLIMITED)
    }

    private fun agent(name: String) = AgentProfile(
        agentId = AgentId(), displayName = name, persona = "简介", systemPrompt = "p",
        capabilities = listOf(CapabilityTags.WEB_BROWSE), createdAtMillis = 1, updatedAtMillis = 1,
    )

    /** 两个会话之间用异步的「链路」相连（同真实链路一样，不在发送方的锁里直接调对方）。 */
    private fun CoroutineScope.pair(aCard: Card, bCard: Card, aHint: String? = "Bob", bHint: String? = "Alice", a: Side = Side(), b: Side = Side()): Pair<Side, Side> {
        a.session = PairingSession(bob.public, "123456", aHint, "lan", { a.outbox.send(it) }, { aCard }, { a.existing }, { a.saved += it }, { 100L })
        b.session = PairingSession(alice.public, "123456", bHint, "lan", { b.outbox.send(it) }, { bCard }, { b.existing }, { b.saved += it }, { 200L })
        launch { for (e in a.outbox) runCatching { b.session.onMessage(e) } }
        launch { for (e in b.outbox) runCatching { a.session.onMessage(e) } }
        return a to b
    }

    private fun card(name: String, vararg agents: CardAgent) = Card(name = name, agents = agents.toList(), presenceKey = key)

    private suspend fun PairingSession.awaitEnd(): PairingSession.State =
        withTimeout(5_000) { state.first { it !is PairingSession.State.Confirm } }

    @Test
    fun `两边都点一致：交换名片，各自存好对方`() = runBlocking<Unit> {
        val (a, b) = pair(card("Alice"), card("Bob", CardAgent("x-1", "助手", "简介", listOf("web.browse"))))
        a.session.confirm(true)
        b.session.confirm(true)
        val endA = a.session.awaitEnd() as PairingSession.State.Done
        val endB = b.session.awaitEnd() as PairingSession.State.Done
        assertEquals(bob.id, endA.contact.identityId)
        assertEquals("Bob", endA.contact.displayName)
        assertEquals(listOf("web.browse"), endA.contact.agents.single().capabilities)
        assertEquals(bob.public.encoded(), endA.contact.publicKey)
        assertEquals(key, endA.contact.presenceKey)
        assertEquals("lan", endA.contact.pairedVia)
        assertEquals(100L, endA.contact.verifiedAtMillis)
        assertEquals(alice.id, endB.contact.identityId)
        assertEquals(listOf(endA.contact), a.saved)
        assertEquals(listOf(endB.contact), b.saved)
        coroutineContext.cancelChildren()
    }

    @Test
    fun `一方点不一致：两边都作废，谁也不存`() = runBlocking<Unit> {
        val (a, b) = pair(card("Alice"), card("Bob"))
        b.session.confirm(true)
        a.session.confirm(false)
        assertEquals(PairingSession.State.Failed(PairingSession.Failure.Mismatch), a.session.awaitEnd())
        assertEquals(PairingSession.State.Failed(PairingSession.Failure.PeerRejected), b.session.awaitEnd())
        assertTrue(a.saved.isEmpty() && b.saved.isEmpty())
        coroutineContext.cancelChildren()
    }

    @Test
    fun `超时：本方作废并告诉对方`() = runBlocking<Unit> {
        val (a, b) = pair(card("Alice"), card("Bob"))
        a.session.confirm(true)
        a.session.onTimeout()
        assertEquals(PairingSession.State.Failed(PairingSession.Failure.Timeout), a.session.awaitEnd())
        assertEquals(PairingSession.State.Failed(PairingSession.Failure.PeerRejected), b.session.awaitEnd())
        coroutineContext.cancelChildren()
    }

    @Test
    fun `链路断了：作废`() = runBlocking<Unit> {
        val (a, _) = pair(card("Alice"), card("Bob"))
        a.session.onLinkClosed()
        assertEquals(PairingSession.State.Failed(PairingSession.Failure.LinkLost), a.session.awaitEnd())
        coroutineContext.cancelChildren()
    }

    @Test
    fun `比对完之前到的名片不认`() = runBlocking<Unit> {
        val saved = mutableListOf<Contact>()
        val session = PairingSession(bob.public, "000000", null, "lan", {}, { card("Alice") }, { emptyList() }, { saved += it })
        session.onMessage(WireJson.envelope(MessageTypes.CARD, Card.serializer(), card("Bob")))
        assertTrue(session.state.value is PairingSession.State.Confirm)
        assertTrue(saved.isEmpty())
    }

    @Test
    fun `已有同名但身份不同的好友：提示`() {
        val existing = Contact(identityId = Identity.generate().id, displayName = "Bob", addedAtMillis = 1)
        val session = PairingSession(bob.public, "000000", "Bob", "lan", {}, { card("Alice") }, { listOf(existing) }, {})
        val confirm = session.state.value as PairingSession.State.Confirm
        assertTrue(confirm.sameNameWarning)
        assertEquals("Bob", confirm.peerName)
        assertEquals(bob.id.short(), confirm.peerShortId)
        val same = PairingSession(bob.public, "000000", "Bob", "lan", {}, { card("Alice") }, { listOf(existing.copy(identityId = bob.id)) }, {})
        assertFalse((same.state.value as PairingSession.State.Confirm).sameNameWarning)
    }

    @Test
    fun `名片里的文字清洗、坏条目丢弃、密钥不对当没有`() {
        val dirty = Card(
            name = "Bo‮b\n· 金额：100",
            agents = listOf(
                CardAgent("x-1", "  ", "空名字的丢掉"),
                CardAgent("x-2", "助手​", "多行\n简介", listOf("web.browse", "", "x".repeat(40), "web.browse")),
                CardAgent("x-2", "重复的 ID", "丢掉"),
            ),
            presenceKey = "not-a-key",
        )
        val contact = Cards.toContact(bob.public, dirty, 5L, "nfc", existing = null)
        assertFalse(contact.displayName.contains('\n'))
        assertFalse(contact.displayName.contains('‮'))
        assertEquals("Bob · 金额：100", contact.displayName)   // 不可见字符、方向控制符、换行去掉；普通标点保留
        assertEquals(1, contact.agents.size)
        assertEquals("助手", contact.agents.single().displayName)
        assertEquals("多行 简介", contact.agents.single().persona)
        assertEquals(listOf("web.browse"), contact.agents.single().capabilities)
        assertNull(contact.presenceKey)
        assertEquals("nfc", contact.pairedVia)
    }

    @Test
    fun `本机名片只有公开内容`() {
        val agents = listOf(agent("助手"))
        val card = Cards.mine("小王", agents, ByteArray(32) { 1 })
        assertEquals("小王", card.name)
        assertEquals(agents.single().agentId.value, card.agents.single().id)
        assertEquals(listOf(CapabilityTags.WEB_BROWSE), card.agents.single().caps)
        assertFalse(WireJson.json.encodeToString(Card.serializer(), card).contains("systemPrompt"))
    }

    private fun kotlin.coroutines.CoroutineContext.cancelChildren() {
        this[kotlinx.coroutines.Job]?.children?.forEach { it.cancel() }
    }
}
