package com.wangzan101.mika.peer.wire

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.util.UUID

/**
 * 链路上每条消息的外层：类型、编号、回应哪一条、正文。先解外层，再按 [t] 交给对应的处理器；
 * 不认识的类型回 `nack{code=unsupported}` 并忽略，不断开——新旧版本可以共存。
 */
@Serializable
data class Envelope(
    /** 类型，见 [MessageTypes]。 */
    val t: String,
    /** 本条编号（UUID）；收方据此去重并在 ack 里引用。 */
    val id: String,
    /** 回应的是哪一条的 [id]。 */
    val re: String? = null,
    val body: JsonObject = JsonObject(emptyMap()),
)

/** 编解码。正文按各自的数据类解，未知字段忽略；解不开一律 [WireException]，由收方回 nack，不断链。 */
object WireJson {
    val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
        explicitNulls = false
    }

    fun encode(e: Envelope): ByteArray = json.encodeToString(Envelope.serializer(), e).toByteArray(Charsets.UTF_8)

    fun decode(bytes: ByteArray): Envelope = try {
        json.decodeFromString(Envelope.serializer(), bytes.toString(Charsets.UTF_8))
    } catch (e: Exception) {
        throw WireException(Nack.BAD_ENVELOPE)
    }

    fun <T> body(e: Envelope, serializer: KSerializer<T>): T = try {
        json.decodeFromJsonElement(serializer, e.body)
    } catch (_: Exception) {
        throw WireException(Nack.BAD_REQUEST)
    }

    fun <T> envelope(t: String, serializer: KSerializer<T>, body: T, re: String? = null, id: String = newId()): Envelope =
        Envelope(t, id, re, json.encodeToJsonElement(serializer, body).jsonObject)

    /** 没有正文的消息（ping、card.get……）。 */
    fun bare(t: String, re: String? = null, id: String = newId()): Envelope = Envelope(t, id, re)

    fun ack(of: Envelope): Envelope = bare(MessageTypes.ACK, re = of.id)

    fun nack(of: Envelope, code: String): Envelope = envelope(MessageTypes.NACK, Nack.serializer(), Nack(code), re = of.id)

    fun newId(): String = UUID.randomUUID().toString()
}

class WireException(val code: String) : Exception(code)
