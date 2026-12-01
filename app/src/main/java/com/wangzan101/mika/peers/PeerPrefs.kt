package com.wangzan101.mika.peers

import android.content.Context
import android.content.SharedPreferences
import com.wangzan101.mika.peer.agent.AgentId
import com.wangzan101.mika.peer.agent.AgentProfile
import com.wangzan101.mika.peer.agent.ModelConfig
import com.wangzan101.mika.peer.contact.Contact
import com.wangzan101.mika.peer.identity.Identity
import com.wangzan101.mika.peer.identity.IdentityId
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * 本机身份与好友名单的 SharedPreferences 存储（P0）。
 * 身份 keyset 暂明文存 prefs；后续换 KeystoreKeyCipher 加密落盘（见设计文档 P0 备注）。
 */
class PeerPrefs(private val prefs: SharedPreferences) {
    private val json = Json { ignoreUnknownKeys = true }

    /** 本机身份：首次访问生成并落盘，之后一直复用。 */
    val identity: Identity by lazy {
        val stored = prefs.getString(KEY_IDENTITY, null)
        if (stored != null) {
            runCatching { Identity.deserialize(stored) }.getOrElse { Identity.generate() }
        } else {
            Identity.generate().also { prefs.edit().putString(KEY_IDENTITY, it.serialize()).apply() }
        }
    }

    fun contacts(): List<Contact> {
        val stored = prefs.getString(KEY_CONTACTS, null) ?: return emptyList()
        return runCatching { json.decodeFromString<List<Contact>>(stored) }.getOrDefault(emptyList())
    }

    fun upsertContact(contact: Contact) {
        val next = contacts().filterNot { it.identityId == contact.identityId } + contact
        prefs.edit().putString(KEY_CONTACTS, json.encodeToString(next)).apply()
    }

    fun deleteContact(identityId: IdentityId) {
        val next = contacts().filterNot { it.identityId == identityId }
        prefs.edit().putString(KEY_CONTACTS, json.encodeToString(next)).apply()
    }

    /**
     * 本机 agent 列表；首次访问自动内置默认 chief agent「Mika」（即 App 本体助手）。
     * chief 固定 agentId，不可删除。
     */
    fun agents(): List<AgentProfile> {
        val stored = prefs.getString(KEY_AGENTS, null)
        if (stored != null) {
            return runCatching { json.decodeFromString<List<AgentProfile>>(stored) }.getOrDefault(emptyList())
        }
        val chief = chiefAgent(identity.id)
        prefs.edit().putString(KEY_AGENTS, json.encodeToString(listOf(chief))).apply()
        return listOf(chief)
    }

    fun saveAgent(profile: AgentProfile) {
        val next = agents().filterNot { it.agentId == profile.agentId } + profile
        prefs.edit().putString(KEY_AGENTS, json.encodeToString(next)).apply()
    }

    fun deleteAgent(agentId: AgentId) {
        require(agentId != CHIEF_AGENT_ID) { "内置主管 agent 不可删除" }
        val next = agents().filterNot { it.agentId == agentId }
        prefs.edit().putString(KEY_AGENTS, json.encodeToString(next)).apply()
    }

    companion object {
        private const val KEY_IDENTITY = "identity_keyset"
        private const val KEY_CONTACTS = "contacts"
        private const val KEY_AGENTS = "agents"
        private const val PREFS = "peer"

        /** 内置 chief agent 的固定 ID。 */
        val CHIEF_AGENT_ID = AgentId("chief-mika")

        /** 默认 chief agent：Mika 本体，能力全集；system prompt 由 App 本体决定。 */
        private fun chiefAgent(ownerId: IdentityId) = AgentProfile(
            agentId = CHIEF_AGENT_ID,
            ownerId = ownerId,
            displayName = "Mika",
            persona = "内置主管：Mika 本体助手，能做 Mika 能做的一切",
            systemPrompt = "内置主管 agent，system prompt 由 Mika 本体决定",
            capabilities = AgentCapabilities.catalog,
            modelConfig = ModelConfig("app-main", "app-main", "app-main"),
            createdAtMillis = System.currentTimeMillis(),
            updatedAtMillis = System.currentTimeMillis(),
        )

        fun get(context: Context): PeerPrefs =
            PeerPrefs(context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE))
    }
}
