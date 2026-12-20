package com.wangzan101.mika.settings

import com.wangzan101.mika.core.model.ProviderHeaderPolicy
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.util.Base64

data class ProviderHttpHeader(
    val name: String,
    val value: String,
    val enabled: Boolean = true,
)

object ProviderHttpHeaders {
    const val API_KEY_PLACEHOLDER = "{{apiKey}}"

    fun validate(headers: List<ProviderHttpHeader>): Boolean {
        val names = mutableSetOf<String>()
        return headers.all { h ->
            val normalized = h.name.trim().lowercase()
            ProviderHeaderPolicy.isLegal(h.name, h.value) && names.add(normalized)
        }
    }

    fun resolve(headers: List<ProviderHttpHeader>, apiKey: String?): Map<String, String> = buildMap {
        headers.filter { it.enabled }.forEach { header ->
            if (header.value.contains(API_KEY_PLACEHOLDER) && apiKey.isNullOrEmpty()) return@forEach
            val value = header.value.replace(API_KEY_PLACEHOLDER, apiKey.orEmpty())
            if (ProviderHeaderPolicy.isLegal(header.name, value)) put(header.name, value)
        }
    }

    internal fun encode(headers: List<ProviderHttpHeader>): String = buildJsonArray {
        headers.forEach { header ->
            addJsonObject {
                put("name", header.name)
                put("value", header.value)
                if (!header.enabled) put("enabled", false)
            }
        }
    }.toString()

    internal fun decode(raw: String): List<ProviderHttpHeader> = runCatching {
        Json.parseToJsonElement(raw).jsonArray.mapNotNull { item ->
            val obj = item.jsonObject
            val name = (obj["name"] as? JsonPrimitive)?.content ?: return@mapNotNull null
            val value = (obj["value"] as? JsonPrimitive)?.content ?: return@mapNotNull null
            ProviderHttpHeader(name, value, (obj["enabled"] as? JsonPrimitive)?.content?.toBoolean() ?: true)
        }.filter { ProviderHeaderPolicy.isLegal(it.name, it.value) }
    }.getOrDefault(emptyList())
}

internal class ProviderHeaderSecrets(
    private val file: File,
    private val cipher: KeyCipher,
) {
    private var values: Map<String, String> = emptyMap()

    fun load() {
        values = if (!file.isFile) emptyMap() else runCatching {
            Json.parseToJsonElement(file.readText()).jsonObject.mapValues { it.value.jsonPrimitive.content }
        }.getOrDefault(emptyMap())
    }

    fun get(providerId: String): List<ProviderHttpHeader> = synchronized(this) {
        val encoded = values[providerId] ?: return emptyList()
        runCatching { ProviderHttpHeaders.decode(String(cipher.decrypt(Base64.getDecoder().decode(encoded)))) }
            .getOrDefault(emptyList())
    }

    fun set(providerId: String, headers: List<ProviderHttpHeader>, write: (String) -> Unit) {
        require(ProviderHttpHeaders.validate(headers))
        synchronized(this) {
            values = if (headers.isEmpty()) values - providerId else values + (providerId to Base64.getEncoder().encodeToString(
                cipher.encrypt(ProviderHttpHeaders.encode(headers).toByteArray()),
            ))
            val json = buildJsonObject { values.forEach { (id, encrypted) -> put(id, encrypted) } }.toString()
            write(json)
        }
    }

    fun remove(providerId: String, write: (String) -> Unit) {
        synchronized(this) {
            if (providerId !in values) return
            values = values - providerId
            val json = buildJsonObject { values.forEach { (id, encrypted) -> put(id, encrypted) } }.toString()
            write(json)
        }
    }
}

fun ProviderStore.providerHeaders(providerId: String): List<ProviderHttpHeader> = headerSecrets.get(providerId)

fun ProviderStore.setProviderHeaders(providerId: String, headers: List<ProviderHttpHeader>) {
    headerSecrets.set(providerId, headers) { text -> writeAtomically(headerFile, text) }
}

internal fun ProviderStore.clearProviderHeaders(providerId: String) {
    headerSecrets.remove(providerId) { text -> writeAtomically(headerFile, text) }
}
