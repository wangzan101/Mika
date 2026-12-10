package com.wangzan101.mika.calls.persona

import android.content.Context
import android.util.Log
import com.wangzan101.mika.calls.CallTaskBrief
import com.wangzan101.mika.core.agent.RetryingChatModel
import com.wangzan101.mika.core.model.Author
import com.wangzan101.mika.core.model.ChatModel
import com.wangzan101.mika.core.model.Message
import com.wangzan101.mika.core.model.ModelRole
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.model.Role
import com.wangzan101.mika.frontdesk.deskModel
import com.wangzan101.mika.settings.DecisionSettings
import com.wangzan101.mika.settings.ProviderStore
import com.wangzan101.mika.settings.modelForRoleConfig
import com.wangzan101.mika.settings.configById
import com.wangzan101.mika.settings.effectiveRoles
import com.wangzan101.mika.voice.model.ThinkModel
import com.wangzan101.mika.voice.model.VoiceModelEnvironment
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.concurrent.ConcurrentHashMap

/** 把人设卡/机主资料/预合成流程接到电话上的胶水(读设置、建模型、拼提示词)。 */
object PersonaCalls {
    private const val TAG = "MikaPersona"

    /** Jev 选中那一条的概率不到这个数就不播预合成的句子,改由模型现想(内部常量,界面上不放)。 */
    const val JEV_THRESHOLD = 0.85

    /**
     * 电话思考模型:沿用作者「语音 › 通话方式 › 想」的选择(自定模型 / 主模型 / 轻模型,及开关控制的备援链),
     * 和前台、语音通话同一套([deskModel]);只是把本通电话的思考档位 [effort] 带上——平时 low、紧急电话 medium。
     * 作者的设置里没有档位这一项,所以档位是代码里的规则:选主/轻模型时经 mainEffort 传入(前台电话本来就这么传 low);
     * 选自定模型时作者不传档位,这里对主模型和每个备援都按 [effort] 建(模型不支持该档位时自动不带)。
     */
    fun thinkModel(context: Context, effort: String): ChatModel? {
        val selections = runCatching { VoiceModelEnvironment.get(context).catalog.state.value.selections }.getOrNull()
        if (selections?.think == ThinkModel.Own) runCatching {
            val store = ProviderStore.get(context)
            val primaryId = selections.thinkOwnConfigId
            val primary = primaryId?.let { store.modelForRoleConfig(ModelRole.Main, it, roleEffort = effort) }
            if (primary != null) {
                val backups = if (!selections.thinkUseFallbackChain) emptyList() else selections.thinkOwnFallbacks
                    .asSequence().filter { it != primaryId }.distinct()
                    .mapNotNull { store.modelForRoleConfig(ModelRole.Main, it, roleEffort = effort) }.toList()
                return RetryingChatModel(listOf(primary) + backups) // 上游 #6133523c，一时故障先同模型重试再换备援
            }
        }.onFailure { Log.w(TAG, "own think model failed: ${it.message}") }
        // 选「轻量模型」时 deskModel 只把档位换到主模型上,轻量模型仍按设置里的档位(实测这台设成 max,
        // gpt-6.1-terra 写一份计划要 90 秒,low 约 16 秒)。电话里按本通的档位重建轻量模型和它的备援。
        if (selections?.think == ThinkModel.Light) runCatching {
            val store = ProviderStore.get(context)
            val choices = store.effectiveRoles()
            val lightId = choices.resolveConfig(ModelRole.Light)
            val primary = lightId?.let { store.modelForRoleConfig(ModelRole.Light, it, roleEffort = effort) }
            if (primary != null) {
                Log.i(TAG, "think model: light ${store.configById(lightId)?.model} effort=$effort")
                val backups = if (!selections.thinkUseFallbackChain) emptyList() else choices.fallbacks(ModelRole.Light)
                    .asSequence().filter { it != lightId }.distinct()
                    .mapNotNull { store.modelForRoleConfig(ModelRole.Light, it, roleEffort = effort) }.toList()
                return RetryingChatModel(listOf(primary) + backups) // 上游 #6133523c，一时故障先同模型重试再换备援
            }
            Log.w(TAG, "light model is a group or same-as-main: its own effort applies")
        }.onFailure { Log.w(TAG, "light think model failed: ${it.message}") }
        return deskModel(context, mainEffort = effort)
    }

    /** 一通外拨电话的任务文字(目标 + 必问 + 背景 + 边界),再按测试页 full_task 带上勾选的机主资料。 */
    fun fullTask(brief: CallTaskBrief, cfg: CallPersonaConfig): String {
        val raw = buildString {
            append(brief.goal.trim())
            if (brief.questions.isNotEmpty()) append("\n必问：").append(brief.questions.joinToString("；"))
            if (brief.context.isNotBlank()) append("\n背景：").append(brief.context.trim())
            if (brief.constraints.isNotBlank()) append("\n边界：").append(brief.constraints.trim())
        }
        return PhoneScript.fullTask(raw, cfg.profile)
    }

    /**
     * 这通电话的场景:任务套了场景模板就用模板的场景类型,否则按任务文字猜([PhoneScript.sceneFor])。
     * 必问清单、紧急口吻、不挂断、medium 档位都跟着它走。
     */
    fun scene(brief: CallTaskBrief?, fullTask: String): String? = PhoneScript.sceneFor(brief?.scene, fullTask)

    fun isEmergency(scene: String?): Boolean = scene in PhoneScript.EMERGENCY

    /**
     * 接在电话系统提示后面的人设与说话规则。外拨有任务时带上现想规则、紧急口吻和完整任务;来电只带人设和勾选的机主资料。
     * [tags] 只在标准通话(文字 → Fish 朗读)时给,实时语音模型会把方括号念出来。
     */
    fun systemBlock(cfg: CallPersonaConfig, fullTask: String?, scene: String?, tags: Boolean): String {
        if (!cfg.enabled) return ""
        return buildString {
            append("\n\n【电话人设与说话规则（优先于前面的语气要求）】")
            append(PhoneScript.personaPrompt(cfg.card, cfg.fishTags && tags, PhoneScript.ownerCall(cfg.profile)))
            if (cfg.focus) append("\n\n").append(PhoneScript.FOCUS_RULE)
            if (fullTask != null) {
                append("\n\n【现想时的规则】\n").append(PhoneScript.LIVE_RULES)
                if (isEmergency(scene)) append("\n\n").append(PhoneScript.EMERG_RULE)
                append("\n\n【本次任务（含勾选的机主资料）】\n").append(fullTask)
            } else {
                append("\n\n【机主资料（只用勾选的这些）】\n").append(cfg.profile)
            }
        }
    }

    /** 建一通外拨电话的预合成计划器;Jev 用设置里「Jev 判断」那一项,没开就只按开场确认 + 现想。 */
    fun planner(context: Context, cfg: CallPersonaConfig, fullTask: String, scene: String?): CallPlanner {
        val models = ConcurrentHashMap<String, ChatModel>()
        val app = context.applicationContext
        val decision = runCatching { DecisionSettings.get(app).createModel() }.getOrNull()
        if (decision == null) Log.w(TAG, "Jev not configured: branches will not be picked, replies go to the live model")
        return CallPlanner(
            task = fullTask, scene = scene, card = cfg.card, fishTags = cfg.fishTags, focus = cfg.focus, threshold = JEV_THRESHOLD, baseEffort = "low",
            chat = { system, user, effort ->
                val model = models[effort] ?: thinkModel(app, effort)?.also { models[effort] = it } ?: error("no chat model")
                val reply = withTimeout(45_000L) {
                    model.complete(system, listOf(Message(Role.User, listOf(Part.Text(user)), Author.User)), emptyList())
                }
                reply.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }
            },
            jev = decision?.let { d ->
                { state, instructions, options ->
                    val c = d.choose(buildJsonObject { state.forEach { (k, v) -> put(k, v) } }, instructions, options, null)
                    c.choice to c.probability
                }
            },
            log = { Log.i(TAG, it) },
        )
    }
}
