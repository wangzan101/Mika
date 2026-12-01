package com.wangzan101.mika.peers

import android.content.Context
import android.content.SharedPreferences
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

    companion object {
        private const val KEY_IDENTITY = "identity_keyset"
        private const val KEY_CONTACTS = "contacts"
        private const val PREFS = "peer"

        fun get(context: Context): PeerPrefs =
            PeerPrefs(context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE))
    }
}
