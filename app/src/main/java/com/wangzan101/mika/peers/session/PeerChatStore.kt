package com.wangzan101.mika.peers.session

import com.wangzan101.mika.core.workspace.AtomicFiles
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File

/**
 * 发起方的聊天记录：每个会话一个文件（`files/peer/chats/<sid>.json`），只存在本机，不上传、不对账。
 * 记我发出的消息、对方交回的内容（按投递编号去重）与状态变化；运行的步骤与流式文字只在内存里显示（[PeerLive]）。
 */
class PeerChatStore(private val dir: File) {
    @Serializable
    sealed interface Entry {
        val at: Long

        /** 我发出的一条。 */
        @Serializable
        @SerialName("me")
        data class Mine(override val at: Long, val msgId: String, val text: String) : Entry

        /** 对方交回的：结果、提问、通知、进度。 */
        @Serializable
        @SerialName("out")
        data class Out(
            override val at: Long,
            val deliveryId: String,
            val kind: String,
            val text: String,
            val title: String? = null,
            val askId: String? = null,
        ) : Entry

        /** 状态变化：[code] 见 [PeerSessionHub] 的 STATUS_* 常量；[arg] 是排位、截止时间之类。 */
        @Serializable
        @SerialName("status")
        data class Status(override val at: Long, val code: String, val arg: String? = null) : Entry
    }

    private val json = Json { ignoreUnknownKeys = true; classDiscriminator = "type" }
    private val serializer = ListSerializer(Entry.serializer())
    private val flows = HashMap<String, MutableStateFlow<List<Entry>>>()

    @Synchronized
    fun entries(sid: String): StateFlow<List<Entry>> = flow(sid).asStateFlow()

    /** 追加一条；[Entry.Out] 按投递编号去重（对方重发安全）。返回是否真的加上了。 */
    @Synchronized
    fun append(sid: String, entry: Entry): Boolean {
        val f = flow(sid)
        if (entry is Entry.Out && f.value.any { it is Entry.Out && it.deliveryId == entry.deliveryId }) return false
        val next = (f.value + entry).takeLast(MAX_ENTRIES)
        dir.mkdirs()
        runCatching { AtomicFiles.write(file(sid), json.encodeToString(serializer, next), durable = false) }
        f.value = next
        return true
    }

    @Synchronized
    fun delete(sid: String) {
        file(sid).delete()
        flows.remove(sid)
    }

    private fun flow(sid: String): MutableStateFlow<List<Entry>> = flows.getOrPut(sid) { MutableStateFlow(read(sid)) }

    private fun read(sid: String): List<Entry> = runCatching {
        file(sid).takeIf { it.isFile }?.let { json.decodeFromString(serializer, it.readText()) }
    }.getOrNull().orEmpty()

    private fun file(sid: String) = File(dir, sid.filter { it.isLetterOrDigit() || it == '-' } + ".json")

    companion object {
        /** 一个会话最多留这么多条（只留最近的）。 */
        const val MAX_ENTRIES = 2_000
    }
}
