package com.wangzan101.mika.peer.store

import com.wangzan101.mika.peer.agent.AgentId
import com.wangzan101.mika.peer.agent.AgentProfile
import com.wangzan101.mika.peer.agent.ChiefAgent
import com.wangzan101.mika.peer.contact.Contact
import com.wangzan101.mika.peer.grant.Grant
import com.wangzan101.mika.peer.grant.GrantStatus
import com.wangzan101.mika.peer.identity.IdentityId

/**
 * 好友功能的存储接口。app 侧是加密目录下的文件实现（FilePeerStore），
 * [InMemoryPeerStore] 留给测试与纯逻辑使用。
 */

interface AgentStore {
    /** 主管「Mika」始终在、排第一（见 [ChiefAgent]）。 */
    fun listAgents(): List<AgentProfile>
    fun agentById(agentId: AgentId): AgentProfile?

    /** 新建或更新；主管只保存可改的部分（人格简介）。 */
    fun saveAgent(profile: AgentProfile)

    /** 删除自定义 agent；删主管抛 [IllegalArgumentException]。 */
    fun deleteAgent(agentId: AgentId)
}

interface ContactStore {
    fun listContacts(): List<Contact>
    fun contactById(identityId: IdentityId): Contact?
    fun upsertContact(contact: Contact)
    fun deleteContact(identityId: IdentityId)
}

interface GrantStore {
    fun listGrants(): List<Grant>
    fun grantsForAgent(agentId: AgentId): List<Grant>
    fun activeGrantFor(agentId: AgentId, friendId: IdentityId): Grant?
    fun upsertGrant(grant: Grant)
}

class InMemoryPeerStore(
    private val chiefPersona: String = ChiefAgent.NAME,
    private val clock: () -> Long = { 0L },
) : AgentStore, ContactStore, GrantStore {
    private val agents = linkedMapOf<AgentId, AgentProfile>()
    private val contacts = linkedMapOf<IdentityId, Contact>()
    private val grants = linkedMapOf<String, Grant>()

    override fun listAgents(): List<AgentProfile> =
        ChiefAgent.ensure(agents.values.toList()) { ChiefAgent.create(chiefPersona, clock()) }

    override fun agentById(agentId: AgentId): AgentProfile? = listAgents().firstOrNull { it.agentId == agentId }

    override fun saveAgent(profile: AgentProfile) {
        agents[profile.agentId] = if (profile.isChief) ChiefAgent.pin(profile) else profile
    }

    override fun deleteAgent(agentId: AgentId) {
        require(agentId != AgentId.CHIEF) { "内置主管 agent 不可删除" }
        agents.remove(agentId)
    }

    override fun listContacts(): List<Contact> = contacts.values.toList()

    override fun contactById(identityId: IdentityId): Contact? = contacts[identityId]

    override fun upsertContact(contact: Contact) {
        contacts[contact.identityId] = contact
    }

    override fun deleteContact(identityId: IdentityId) {
        contacts.remove(identityId)
    }

    override fun listGrants(): List<Grant> = grants.values.toList()

    override fun grantsForAgent(agentId: AgentId): List<Grant> =
        grants.values.filter { it.agentId == agentId }

    override fun activeGrantFor(agentId: AgentId, friendId: IdentityId): Grant? =
        grants.values.firstOrNull {
            it.agentId == agentId && it.friendId == friendId && it.status == GrantStatus.ACTIVE
        }

    override fun upsertGrant(grant: Grant) {
        grants[grant.grantId] = grant
    }
}
