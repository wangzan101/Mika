package com.wangzan101.mika.calls.persona

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 通话人设、机主资料与场景模板的存取,文件 files/call-persona.json。
 *
 * 文件格式 v2:`{"v":2,"enabled","scripted","fish_tags","active_id","personas":[{"id","name","who","ex",…}],"owner":[{"k","v","on"}],
 * "templates":[{"id","name","scene","task","number"?,"contact"?}]}`。`number`/`contact` 是 v31 加的可选项(预存号码和联系人名),
 * 旧文件没有就是空;v30 读到会忽略、再保存时丢掉。`templates` 是 v30 加的:没有这一项(v29 及以前写的文件)就装默认 11 个,
 * 有这一项哪怕是空数组也照用户的来(全删了就是空的)。旧版读到这一项会忽略、再保存时丢掉。
 * v1(v27/v28 写的)没有 `v` 和卡片 id、在用按下标 `active` 记,还带 `threshold`/`think_model` 两项:
 * 读的时候给卡片补 id(默认三张认名字给回固定 id)、把下标换成 id,那两项不再用、下次保存时丢掉。
 */
class CallPersonaSettings private constructor(private val file: File) {
    private var needsMigration = false
    private val mutable = MutableStateFlow(
        (runCatching { read() }.onFailure { Log.w(TAG, "read failed: ${it.message}") }.getOrNull() ?: CallPersonaConfig()).normalized()
    )
    val state: StateFlow<CallPersonaConfig> = mutable.asStateFlow()

    init {
        // v1 文件读进来就按 v2 写回一次,补上的卡片 id 从此固定
        if (needsMigration) runCatching { write(mutable.value) }.onFailure { Log.w(TAG, "migrate failed: ${it.message}") }
    }

    @Synchronized fun update(change: (CallPersonaConfig) -> CallPersonaConfig) {
        val next = change(mutable.value).normalized()
        if (next == mutable.value) return
        mutable.value = next
        runCatching { write(next) }.onFailure { Log.w(TAG, "write failed: ${it.message}") }
    }

    // ---- 人设卡 ----

    fun setActive(id: String) = update { it.copy(activeId = id) }

    /** 新建或改一张卡:[card] 的 id 已在列表里就替换,否则加到末尾(不自动设为在用)。 */
    fun saveCard(card: PersonaCard) = update { c ->
        if (c.personas.any { it.id == card.id }) c.copy(personas = c.personas.map { if (it.id == card.id) card else it })
        else c.copy(personas = c.personas + card.copy(id = card.id.ifBlank { PersonaCard.newId() }))
    }

    fun duplicateCard(id: String) = update { c ->
        val src = c.personas.firstOrNull { it.id == id } ?: return@update c
        val at = c.personas.indexOf(src) + 1
        c.copy(personas = c.personas.take(at) + src.copy(id = PersonaCard.newId(), name = src.name + " 副本") + c.personas.drop(at))
    }

    /** 删一张卡;删的是在用那张时改用第一张。最后一张不能删。 */
    fun deleteCard(id: String) = update { c ->
        if (c.personas.size <= 1) c else c.copy(personas = c.personas.filterNot { it.id == id })
    }

    // ---- 机主资料 ----

    /** [index] 为 null 时加到末尾。 */
    fun saveOwner(index: Int?, item: OwnerItem) = update { c ->
        if (index == null || index !in c.owner.indices) c.copy(owner = c.owner + item)
        else c.copy(owner = c.owner.mapIndexed { i, o -> if (i == index) item else o })
    }

    fun deleteOwner(index: Int) = update { c -> c.copy(owner = c.owner.filterIndexed { i, _ -> i != index }) }

    // ---- 场景模板 ----

    /** 新建或改一个模板:[t] 的 id 已在列表里就替换,否则加到末尾。 */
    fun saveTemplate(t: SceneTemplate) = update { c ->
        if (c.templates.any { it.id == t.id }) c.copy(templates = c.templates.map { if (it.id == t.id) t else it })
        else c.copy(templates = c.templates + t.copy(id = t.id.ifBlank { SceneTemplate.newId() }))
    }

    fun duplicateTemplate(id: String) = update { c ->
        val src = c.templates.firstOrNull { it.id == id } ?: return@update c
        val at = c.templates.indexOf(src) + 1
        c.copy(templates = c.templates.take(at) + src.copy(id = SceneTemplate.newId(), name = src.name + " 副本") + c.templates.drop(at))
    }

    fun deleteTemplate(id: String) = update { c -> c.copy(templates = c.templates.filterNot { it.id == id }) }

    /**
     * 恢复默认:预设的 11 个改回原样(删了的放回原位),用户自己新建/复制的留着排在后面。
     * 给预设模板存过的号码保留(号码是用户的,不是预设内容)。
     */
    fun restoreDefaultTemplates() = update { c ->
        val defaultIds = SceneTemplate.DEFAULTS.map { it.id }.toSet()
        val saved = c.templates.filter { it.id in defaultIds && it.hasNumber }.associateBy { it.id }
        val defaults = SceneTemplate.DEFAULTS.map { d -> saved[d.id]?.let { d.copy(number = it.number, contact = it.contact) } ?: d }
        c.copy(templates = defaults + c.templates.filterNot { it.id in defaultIds })
    }

    private fun read(): CallPersonaConfig? {
        if (!file.isFile) return null
        val o = JSONObject(file.readText(Charsets.UTF_8))
        needsMigration = o.optInt("v", 1) < VERSION
        val personas = o.optJSONArray("personas")?.let { a ->
            (0 until a.length()).map { i ->
                val p = a.getJSONObject(i)
                val name = p.optString("name")
                PersonaCard(name, p.optString("who"), p.optString("ex"), p.optString("hear"), p.optString("wait"),
                    p.optString("whoami"), p.optString("fill_q"), p.optString("fill_s"), p.optString("ack"),
                    id = p.optString("id").ifBlank { PersonaCard.DEFAULTS.firstOrNull { it.name == name }?.id ?: PersonaCard.newId() })
            }
        }.orEmpty().ifEmpty { PersonaCard.DEFAULTS }
        val activeId = o.optString("active_id").takeIf { id -> personas.any { it.id == id } }
            ?: personas.getOrNull(o.optInt("active", 0))?.id // v1:按下标
            ?: personas[0].id
        val owner = o.optJSONArray("owner")?.let { a ->
            (0 until a.length()).map { i -> a.getJSONObject(i).let { OwnerItem(it.optString("k"), it.optString("v"), it.optBoolean("on")) } }
        } ?: CallPersonaConfig.DEFAULT_OWNER
        val templates = o.optJSONArray("templates")?.let { a ->
            (0 until a.length()).map { i ->
                a.getJSONObject(i).let { t ->
                    SceneTemplate(t.optString("id").ifBlank { SceneTemplate.newId() }, t.optString("name"),
                        t.optString("scene").ifBlank { PhoneScript.SCENE_GENERAL }, t.optString("task"),
                        number = t.optString("number").trim(), contact = t.optString("contact").trim())
                }
            }
        } ?: SceneTemplate.DEFAULTS
        return CallPersonaConfig(
            enabled = o.optBoolean("enabled", false),
            scripted = o.optBoolean("scripted", true),
            fishTags = o.optBoolean("fish_tags", false),
            focus = o.optBoolean("focus", true),
            personas = personas,
            activeId = activeId,
            owner = owner,
            templates = templates,
        )
    }

    private fun write(c: CallPersonaConfig) {
        val o = JSONObject()
            .put("v", VERSION)
            .put("enabled", c.enabled).put("scripted", c.scripted).put("fish_tags", c.fishTags).put("focus", c.focus).put("active_id", c.activeId)
            .put("personas", JSONArray().apply {
                c.personas.forEach { p ->
                    put(JSONObject().put("id", p.id).put("name", p.name).put("who", p.who).put("ex", p.examples).put("hear", p.hear)
                        .put("wait", p.wait).put("whoami", p.whoami).put("fill_q", p.fillQ).put("fill_s", p.fillS).put("ack", p.ack))
                }
            })
            .put("owner", JSONArray().apply { c.owner.forEach { put(JSONObject().put("k", it.key).put("v", it.value).put("on", it.on)) } })
            .put("templates", JSONArray().apply {
                c.templates.forEach { t ->
                    val o = JSONObject().put("id", t.id).put("name", t.name).put("scene", t.scene).put("task", t.task)
                    if (t.number.isNotBlank()) o.put("number", t.number)
                    if (t.number.isNotBlank() && t.contact.isNotBlank()) o.put("contact", t.contact)
                    put(o)
                }
            })
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(o.toString(1), Charsets.UTF_8)
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
    }

    companion object {
        private const val TAG = "MikaPersona"
        private const val VERSION = 2
        @Volatile private var instance: CallPersonaSettings? = null
        fun get(context: Context): CallPersonaSettings = instance ?: synchronized(this) {
            instance ?: CallPersonaSettings(File(context.applicationContext.filesDir, "call-persona.json")).also { instance = it }
        }
    }
}
