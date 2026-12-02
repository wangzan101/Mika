package com.wangzan101.mika.peers.store

import android.content.SharedPreferences
import com.wangzan101.mika.peer.agent.AgentId
import com.wangzan101.mika.peer.agent.AgentProfile
import com.wangzan101.mika.peer.contact.AgentRef
import com.wangzan101.mika.peer.contact.Contact
import com.wangzan101.mika.peer.identity.IdentityId
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.jsonArray

/**
 * 旧版（P0 初版，SharedPreferences `peer`）→ `files/peer/` 的一次性迁移。
 * - 自定义 agent 与联系人搬过来：能力从 {tag, 描述} 改成只存标签；自由文本的模型配置丢弃、改为跟随 App
 *   （初版从未按它调用过模型，行为不变）；旧主管只带过来用户改过的人格简介。
 * - 旧身份（明文存的 Tink keyset）不迁移：初版没有发布、也没有好友，按新规则另建身份（[IdentityVault]）。
 * - 搬完删掉旧 key（含明文私钥）。幂等：中途失败时旧数据还在，下次启动再迁，已迁过的不会重复添加。
 */
object PeerPrefsMigration {
    const val PREFS = "peer"
    private const val KEY_IDENTITY = "identity_keyset"
    private const val KEY_CONTACTS = "contacts"
    private const val KEY_AGENTS = "agents"

    /** 初版写死的主管人格简介；没改过的就用新版按界面语言给的默认值。 */
    internal const val LEGACY_CHIEF_PERSONA = "内置主管：Mika 本体助手，能做 Mika 能做的一切"

    fun migrate(prefs: SharedPreferences, store: FilePeerStore) {
        if (listOf(KEY_IDENTITY, KEY_CONTACTS, KEY_AGENTS).none(prefs::contains)) return
        val legacy = decode(prefs.getString(KEY_AGENTS, null), prefs.getString(KEY_CONTACTS, null))
        store.importLegacy(legacy.agents, legacy.contacts, legacy.chiefPersona)
        prefs.edit().remove(KEY_IDENTITY).remove(KEY_CONTACTS).remove(KEY_AGENTS).commit()
    }

    internal data class Legacy(val agents: List<AgentProfile>, val contacts: List<Contact>, val chiefPersona: String?)

    /** 纯函数，便于测试：解不开的整段或条目一律跳过。 */
    internal fun decode(agentsJson: String?, contactsJson: String?): Legacy {
        val agents = array(agentsJson)?.let { FilePeerStore.decodeEach(it, LegacyAgent.serializer()) }.orEmpty()
        val chief = agents.firstOrNull { it.agentId == AgentId.CHIEF }
        val contacts = array(contactsJson)?.let { FilePeerStore.decodeEach(it, LegacyContact.serializer()) }.orEmpty()
        return Legacy(
            agents = agents.filter { it.agentId != AgentId.CHIEF }.mapNotNull { it.toProfile() },
            contacts = contacts.mapNotNull { it.toContact() },
            chiefPersona = chief?.persona?.trim()?.takeIf { it.isNotEmpty() && it != LEGACY_CHIEF_PERSONA },
        )
    }

    private fun array(json: String?) = json?.let { runCatching { FilePeerStore.json.parseToJsonElement(it).jsonArray }.getOrNull() }

    @Serializable
    private data class LegacyCapability(val tag: String)

    @Serializable
    private data class LegacyAgent(
        val agentId: AgentId,
        val displayName: String,
        val persona: String,
        val systemPrompt: String,
        val capabilities: List<LegacyCapability> = emptyList(),
        val createdAtMillis: Long = 0L,
        val updatedAtMillis: Long = 0L,
    ) {
        fun toProfile(): AgentProfile? = runCatching {
            AgentProfile(
                agentId = agentId,
                displayName = displayName.trim(),
                persona = persona.trim(),
                systemPrompt = systemPrompt.trim(),
                capabilities = capabilities.map { it.tag }.distinct(),
                createdAtMillis = createdAtMillis,
                updatedAtMillis = updatedAtMillis,
            )
        }.getOrNull()
    }

    @Serializable
    private data class LegacyAgentRef(
        val agentId: AgentId,
        val displayName: String,
        val persona: String,
        val capabilities: List<LegacyCapability> = emptyList(),
    )

    @Serializable
    private data class LegacyContact(
        val identityId: LegacyId,
        val displayName: String,
        val note: String? = null,
        val verifiedCode: String? = null,
        val agents: List<LegacyAgentRef> = emptyList(),
        val addedAtMillis: Long = 0L,
    ) {
        fun toContact(): Contact? = runCatching {
            Contact(
                identityId = IdentityId(identityId.value),
                displayName = displayName,
                note = note,
                verifiedCode = verifiedCode,
                agents = agents.map { AgentRef(it.agentId, it.displayName, it.persona, it.capabilities.map { c -> c.tag }) },
                addedAtMillis = addedAtMillis,
            )
        }.getOrNull()
    }

    /** 旧 ID 先按原样读出，再交给 [IdentityId] 校验；格式不对的联系人丢弃。 */
    @Serializable
    private data class LegacyId(val value: String)
}
