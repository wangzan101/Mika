package com.wangzan101.mika.peer.store

import com.wangzan101.mika.peer.agent.AgentId
import com.wangzan101.mika.peer.agent.AgentProfile
import com.wangzan101.mika.peer.contact.Contact
import com.wangzan101.mika.peer.grant.Grant
import com.wangzan101.mika.peer.grant.GrantStatus
import com.wangzan101.mika.peer.identity.IdentityId

/**
 * P0 的存储接口：纯内存实现先跑通数据模型；
 * app 侧接入本机私有存储（身份 keyset 需加密落盘）在后续阶段完成。
 */

interface AgentStore {
    fun listAgents(): List<AgentProfile>
    fun agentById(agentId: AgentId): AgentProfile?
    fun saveAgent(profile: AgentProfile)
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

class InMemoryPeerStore : AgentStore, ContactStore, GrantStore {
    private val agents = mutableMapOf<AgentId, AgentProfile>()
    private val contacts = mutableMapOf<IdentityId, Contact>()
    private val grants = mutableMapOf<String, Grant>()

    override fun listAgents(): List<AgentProfile> = agents.values.toList()

    override fun agentById(agentId: AgentId): AgentProfile? = agents[agentId]

    override fun saveAgent(profile: AgentProfile) {
        agents[profile.agentId] = profile
    }

    override fun deleteAgent(agentId: AgentId) {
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
