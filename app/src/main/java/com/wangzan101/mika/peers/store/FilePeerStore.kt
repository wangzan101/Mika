package com.wangzan101.mika.peers.store

import com.wangzan101.mika.core.workspace.AtomicFiles
import com.wangzan101.mika.peer.agent.AgentId
import com.wangzan101.mika.peer.agent.AgentModel
import com.wangzan101.mika.peer.agent.AgentProfile
import com.wangzan101.mika.peer.agent.ChiefAgent
import com.wangzan101.mika.peer.contact.Contact
import com.wangzan101.mika.peer.grant.Grant
import com.wangzan101.mika.peer.identity.IdentityId
import com.wangzan101.mika.peer.store.AgentStore
import com.wangzan101.mika.peer.store.ContactStore
import com.wangzan101.mika.peer.store.GrantStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonArray
import java.io.File

/**
 * 好友、agent、授权分文件存在 `files/peer/` 下（App 私有目录），内存里各一份 [StateFlow]：
 * 每次修改先算出新列表、原子写盘，成功后再发布；写盘失败照常抛出，界面照实提示。
 *
 * 读入时：主管「Mika」始终补齐并排第一（[ChiefAgent.ensure]，只在内存里补，不为此写盘）；
 * 文件整体解析不了就改名留底、按空列表开始；个别条目解析不了只丢那几条，并复制一份原文件留底。
 */
class FilePeerStore(
    private val dir: File,
    /** 主管的默认人格简介（按当前界面语言）。 */
    private val chiefPersona: () -> String,
    private val clock: () -> Long = System::currentTimeMillis,
    /** 还没设昵称时名片上用的名字（如机型）。 */
    private val defaultNickname: () -> String = { ChiefAgent.NAME },
) : AgentStore, ContactStore, GrantStore {
    private val agentsFile = File(dir, "agents-v1.json")
    private val contactsFile = File(dir, "contacts-v1.json")
    private val grantsFile = File(dir, "grants-v1.json")
    private val profileFile = File(dir, "profile-v1.json")

    private val _agents = MutableStateFlow(withChief(read(agentsFile, AgentProfile.serializer())))
    val agents: StateFlow<List<AgentProfile>> = _agents.asStateFlow()

    private val _contacts = MutableStateFlow(read(contactsFile, Contact.serializer()))
    val contacts: StateFlow<List<Contact>> = _contacts.asStateFlow()

    private val _grants = MutableStateFlow(read(grantsFile, Grant.serializer()))
    val grants: StateFlow<List<Grant>> = _grants.asStateFlow()

    private val _profile = MutableStateFlow(readProfile())
    /** 本机的公开资料（名片上的昵称）。 */
    val profile: StateFlow<PeerProfile> = _profile.asStateFlow()

    /** 改昵称：去掉首尾空白，最多 [PeerProfile.MAX_NICKNAME] 个字符；空的不收。 */
    @Synchronized
    fun setNickname(name: String) {
        val trimmed = name.trim().let { if (it.codePointCount(0, it.length) > PeerProfile.MAX_NICKNAME) it.substring(0, it.offsetByCodePoints(0, PeerProfile.MAX_NICKNAME)) else it }
        require(trimmed.isNotBlank()) { "昵称不能为空" }
        writeProfile(_profile.value.copy(nickname = trimmed))
    }

    /** 「让好友找到我」：关掉后不起好友服务、不广播、已有链路断开。 */
    @Synchronized
    fun setDiscoverable(on: Boolean) {
        writeProfile(_profile.value.copy(discoverable = on))
    }

    private fun writeProfile(next: PeerProfile) {
        dir.mkdirs()
        AtomicFiles.write(profileFile, json.encodeToString(PeerProfile.serializer(), next), durable = true)
        _profile.value = next
    }

    // ---- agent ----

    override fun listAgents(): List<AgentProfile> = _agents.value

    override fun agentById(agentId: AgentId): AgentProfile? = _agents.value.firstOrNull { it.agentId == agentId }

    @Synchronized
    override fun saveAgent(profile: AgentProfile) {
        val saved = if (profile.isChief) ChiefAgent.pin(profile) else profile
        val current = _agents.value
        val next = if (current.any { it.agentId == saved.agentId }) {
            current.map { if (it.agentId == saved.agentId) saved else it }
        } else {
            current + saved
        }
        write(agentsFile, AgentProfile.serializer(), next)
        _agents.value = next
    }

    @Synchronized
    override fun deleteAgent(agentId: AgentId) {
        require(agentId != AgentId.CHIEF) { "内置主管 agent 不可删除" }
        val next = _agents.value.filterNot { it.agentId == agentId }
        write(agentsFile, AgentProfile.serializer(), next)
        _agents.value = next
    }

    /** 被 agent 引用的模型配置：交给模型设置的 `externalConfigReferences`，免得被当成没人用而清理掉。 */
    fun referencedModelConfigIds(): Set<String> =
        _agents.value.mapNotNull { (it.model as? AgentModel.Config)?.configId }.toSet()

    // ---- 联系人 ----

    override fun listContacts(): List<Contact> = _contacts.value

    override fun contactById(identityId: IdentityId): Contact? = _contacts.value.firstOrNull { it.identityId == identityId }

    @Synchronized
    override fun upsertContact(contact: Contact) {
        val next = _contacts.value.filterNot { it.identityId == contact.identityId } + contact
        write(contactsFile, Contact.serializer(), next)
        _contacts.value = next
    }

    /**
     * 只更新还在的联系人：在同一把锁里读、改、写。与 [deleteContact] 互斥——删好友时恰好到达的名片不会把已删的好友写回来。
     * 返回更新后的联系人；不在了返回 null、什么也不写。
     */
    @Synchronized
    fun updateContact(identityId: IdentityId, transform: (Contact) -> Contact): Contact? {
        val current = _contacts.value.firstOrNull { it.identityId == identityId } ?: return null
        val updated = transform(current)
        require(updated.identityId == identityId) { "不能改联系人的身份" }
        val next = _contacts.value.map { if (it.identityId == identityId) updated else it }
        write(contactsFile, Contact.serializer(), next)
        _contacts.value = next
        return updated
    }

    @Synchronized
    override fun deleteContact(identityId: IdentityId) {
        val next = _contacts.value.filterNot { it.identityId == identityId }
        write(contactsFile, Contact.serializer(), next)
        _contacts.value = next
    }

    // ---- 授权 ----

    override fun listGrants(): List<Grant> = _grants.value

    @Synchronized
    override fun upsertGrant(grant: Grant) {
        val next = _grants.value.filterNot { it.grantId == grant.grantId } + grant
        write(grantsFile, Grant.serializer(), next)
        _grants.value = next
    }

    /** 原子地：同一键原来的有效授权作废，[grant] 成为唯一有效的一条（一次写盘）。 */
    @Synchronized
    override fun putGrant(grant: Grant, nowMillis: Long) {
        val next = _grants.value
            .filterNot { it.grantId == grant.grantId }
            .map { if (it.active && it.sameKey(grant)) it.revoke(nowMillis) else it } + grant
        write(grantsFile, Grant.serializer(), next)
        _grants.value = next
    }

    /** 撤销这位好友（或这个 agent）的全部有效授权；返回被撤销的条数。 */
    @Synchronized
    fun revokeGrants(nowMillis: Long, predicate: (Grant) -> Boolean): Int {
        var count = 0
        val next = _grants.value.map { if (it.active && predicate(it)) it.revoke(nowMillis).also { count++ } else it }
        if (count > 0) {
            write(grantsFile, Grant.serializer(), next)
            _grants.value = next
        }
        return count
    }

    // ---- 旧数据迁移 ----

    /**
     * 迁移旧版数据（[PeerPrefsMigration]）：只补本机还没有的 agent 与联系人，重复执行不会重复添加；
     * 旧主管只带过来用户改过的人格简介。
     */
    @Synchronized
    fun importLegacy(agents: List<AgentProfile>, contacts: List<Contact>, legacyChiefPersona: String? = null) {
        val currentAgents = _agents.value
        val known = currentAgents.map { it.agentId }.toSet()
        val chief = currentAgents.first { it.isChief }
        val nextChief = legacyChiefPersona?.takeIf { it.isNotBlank() }?.let { chief.copy(persona = it) } ?: chief
        val nextAgents = withChief(listOf(nextChief) + currentAgents.drop(1) + agents.filter { !it.isChief && it.agentId !in known })
        if (nextAgents != currentAgents) {
            write(agentsFile, AgentProfile.serializer(), nextAgents)
            _agents.value = nextAgents
        }
        val knownContacts = _contacts.value.map { it.identityId }.toSet()
        val newContacts = contacts.filter { it.identityId !in knownContacts }.distinctBy { it.identityId }
        if (newContacts.isNotEmpty()) {
            val next = _contacts.value + newContacts
            write(contactsFile, Contact.serializer(), next)
            _contacts.value = next
        }
    }

    private fun readProfile(): PeerProfile {
        if (!profileFile.exists()) return PeerProfile(defaultNickname())
        return runCatching { json.decodeFromString(PeerProfile.serializer(), profileFile.readText()) }
            .getOrNull()?.takeIf { it.nickname.isNotBlank() }
            ?: PeerProfile(defaultNickname()).also { AtomicFiles.quarantine(profileFile, AtomicFiles.Quarantine.RenameCorrupt) }
    }

    private fun withChief(agents: List<AgentProfile>): List<AgentProfile> =
        ChiefAgent.ensure(agents) { ChiefAgent.create(chiefPersona(), clock()) }

    private fun <T> read(file: File, serializer: KSerializer<T>): List<T> {
        if (!file.exists()) return emptyList()
        val array = try {
            json.parseToJsonElement(file.readText()).jsonArray
        } catch (_: Exception) {
            AtomicFiles.quarantine(file, AtomicFiles.Quarantine.RenameCorrupt)
            return emptyList()
        }
        val items = decodeEach(array, serializer)
        if (items.size != array.size) runCatching { AtomicFiles.quarantine(file, AtomicFiles.Quarantine.CopyCorrupt) }
        return items
    }

    private fun <T> write(file: File, serializer: KSerializer<T>, items: List<T>) {
        dir.mkdirs()
        AtomicFiles.write(file, json.encodeToString(ListSerializer(serializer), items), durable = true)
    }

    internal companion object {
        val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        /** 逐条解码：坏掉的条目（字段缺失、校验不过）跳过，不连累整份列表。 */
        fun <T> decodeEach(array: JsonArray, serializer: KSerializer<T>): List<T> =
            array.mapNotNull { element -> runCatching { json.decodeFromJsonElement(serializer, element) }.getOrNull() }
    }
}

/** 本机的资料：名片上的昵称（公开），以及「让好友找到我」开关（只在本机）。 */
@kotlinx.serialization.Serializable
data class PeerProfile(val nickname: String, val discoverable: Boolean = true) {
    companion object {
        const val MAX_NICKNAME = 40
    }
}
