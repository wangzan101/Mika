package com.wangzan101.mika.calls.persona

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/** 响铃时准备好的整通电话台词(测试页 do_prep 的结果)。 */
data class CallPlan(
    val opening: String,
    val purpose: String,
    val branches: List<PlanLine>,
    /** 常驻问答 + 通用电话句,整通电话都在。 */
    val faq: List<PlanLine>,
    val facts: Map<String, String>,
    val ack: String,
    val fillQ: String,
    val fillS: String,
    val scene: String?,
    val emergency: Boolean,
    /** 模型写的来意;合成好了、对方还没听到来意时换上它(见 [CallPlanner.adoptPurpose]),在那之前用代码拼的 [purpose]。 */
    val altPurpose: String = "",
) {
    /** 要预合成的所有句子(开场另算,接通时单独合成)。 */
    fun texts(branches: List<PlanLine> = this.branches): List<String> =
        (listOf(purpose, "嗯，好的。", ack, fillQ, fillS) + branches.map { it.say } + faq.map { it.say }).filter { it.isNotBlank() }.distinct()
}

/** 对方一句话之后怎么办(测试页 do_turn 的结果,现想那一步由通话主模型做)。 */
sealed interface TurnDecision {
    /** 对方只是应了一声:不出声。 */
    data object Quiet : TurnDecision
    /** 直接播预合成的话;[ack] 先应一声(确认+问句时)。 */
    data class Say(val say: String, val ack: String?, val source: String, val id: String?, val end: Boolean, val hold: Boolean,
                   val probability: Double?) : TurnDecision
    /** 选不中:先垫 [filler] 再让模型现想;[effort] 现想该用的思考档位。 */
    data class Live(val filler: String, val effort: String, val reason: String?) : TurnDecision
}

data class Said(val us: Boolean, val text: String)

/**
 * 把测试页 server.py 的预合成 + Jev 选播流程搬到手机。只管「说什么」,不碰音频:
 * 场景由调用方给([scene]:套了模板就是模板的场景类型,否则按任务文字猜的);
 * [chat] 调思考模型(系统提示、用户内容、思考档位)返回文字;[jev] 调 Jev(状态、说明、选项)返回 (选中 id, 概率)。
 */
class CallPlanner(
    val task: String,
    /** 场景(见 [PersonaCalls.scene]):决定必问清单和紧急规则。 */
    val scene: String?,
    val card: PersonaCard,
    val fishTags: Boolean,
    val threshold: Double,
    private val baseEffort: String,
    private val chat: suspend (system: String, user: String, effort: String) -> String?,
    private val jev: (suspend (state: Map<String, String>, instructions: String, options: Map<String, String>) -> Pair<String, Double>?)?,
    private val log: (String) -> Unit = {},
    /** 专注事情本身(见 [CallPersonaConfig.focus]):Jev 多一个「无关的话」选项,选中就不接话。 */
    val focus: Boolean = false,
) {
    val emergency: Boolean = scene in PhoneScript.EMERGENCY
    val owner: String = PhoneScript.ownerCall(task.substringAfter("\n机主资料：", ""))
    private val persona: String get() = PhoneScript.personaPrompt(card, fishTags, owner)
    private val prepEffort: String get() = if (emergency) "medium" else baseEffort

    /**
     * 拨号那一刻用代码拼好的计划:开场、来意(按任务文字和人设,不等模型)、确认音、垫话和通用电话句,
     * 不带分支和常驻问答。接通时就按它说;模型写的完整计划([prep])到了再补上分支和问答。
     */
    val quick: CallPlan = quickPlan()

    @Volatile var plan: CallPlan? = quick
        private set
    @Volatile var branches: List<PlanLine> = emptyList()
        private set
    @Volatile var stage: String = "opening"
    @Volatile var prevHold: Boolean = false
    val transcript = java.util.Collections.synchronizedList(mutableListOf<Said>())

    private val kitTexts: Set<String> get() = setOf(card.hear, card.wait, card.whoami, card.fillQ, card.fillS).filter { it.isNotBlank() }.toSet()
    private val ack: String get() = card.ack.ifBlank { PersonaCard.DEFAULTS[0].ack }
    private val fillQ: String get() = card.fillQ.ifBlank { PersonaCard.DEFAULTS[0].fillQ }
    private val fillS: String get() = card.fillS.ifBlank { PersonaCard.DEFAULTS[0].fillS }

    /** 代码拼的计划(见 [quick]);紧急电话的来意按紧急口吻改、补上地址。 */
    private fun quickPlan(): CallPlan {
        val opening = PhoneScript.quickOpening(task, owner, scene)
        var purpose = PhoneScript.quickPurpose(task, owner, scene)
        if (emergency) {
            purpose = PhoneScript.emergVoice(purpose, "", owner)
            val am = PhoneScript.addrIn(task)
            if (am.isNotEmpty() && !purpose.contains(am.takeLast(6))) purpose = purpose.trimEnd('。') + "。地址是$am。"
        }
        purpose = PhoneScript.dedupeName(PhoneScript.secretary(purpose), owner)
        var cl = PhoneScript.callLines(card, emergency).map { it.copy(say = PhoneScript.secretary(it.say)) }
        if (emergency) cl = cl.map { it.copy(say = PhoneScript.emergVoice(it.say, it.whenText, owner)) }
        return CallPlan(opening, purpose, emptyList(), uniq(cl), emptyMap(), ack, fillQ, fillS, scene, emergency)
    }

    /** 模型写的来意已经合成好:对方还没听到来意(还在开场)就换上它。 */
    fun adoptPurpose(text: String) {
        val p = plan ?: return
        if (stage == "opening" && text.isNotBlank()) {
            plan = p.copy(purpose = text)
            log("purpose from model adopted")
        }
    }

    /** 对方说完一句、要现想时先垫的那句(问句垫「我想一下」,别的垫「嗯，好的」);都是预合成过的。 */
    fun fillerFor(heard: String): String = if (PhoneScript.QUESTION_LIVE.containsMatchIn(heard)) fillQ else fillS

    // ---- 拨号后后台:分支、常驻问答(两路并行,各自限时;开场和来意不靠它) ----
    suspend fun prep(): CallPlan? = coroutineScope {
        val req = PhoneScript.requiredFor(scene, task)
        var extra = ""
        if (req.isNotEmpty()) extra += "\n\n必写清单（每条都要写一条 faq，id 必须原样使用）：\n" + req.joinToString("\n") { "- " + it.id + "：对方" + it.ask }
        if (emergency) extra += "\n\n" + PhoneScript.EMERG_RULE
        val t0 = System.currentTimeMillis()
        val faqJob = async {
            runCatching { withTimeoutOrNull(PREP_TIMEOUT_MS) { chat(PhoneScript.FAQ_SYS + persona, "任务：$task$extra", prepEffort) } }
                .onFailure { log("prep faq failed: ${it.message}") }.getOrNull()
                .also { log("prep faq ${if (it == null) "none" else "ok"} after ${System.currentTimeMillis() - t0}ms effort=$prepEffort") }
        }
        val main = runCatching {
            withTimeoutOrNull(PREP_TIMEOUT_MS) { chat(PhoneScript.PREP_SYS + persona, "任务：$task" + (if (emergency) "\n\n" + PhoneScript.EMERG_RULE else ""), prepEffort) }
        }.onFailure { log("prep failed: ${it.message}") }.getOrNull()
        log("prep main ${if (main == null) "none" else "ok"} after ${System.currentTimeMillis() - t0}ms effort=$prepEffort")
        val faqText = faqJob.await()
        val fj0 = parseJson(faqText)
        // 主计划没回来:有常驻问答就只补问答,开场、来意照代码拼的;两样都没有就整通按代码拼的计划 + 现想
        val j = parseJson(main) ?: if (fj0 == null) {
            log("prep: no JSON, keep quick plan"); return@coroutineScope null
        } else JsonObject(emptyMap())
        val fj = fj0 ?: JsonObject(emptyMap())
        val faq = lines(fj["faq"], faq = true).toMutableList()
        val have = faq.map { it.id }.toSet()
        for (r in req) if (r.id !in have) {
            faq += PlanLine(r.id, "对方" + r.ask,
                if (emergency) "这个我不清楚，机主就在现场，请直接回拨这个号码找他。" else "这个我还真不清楚，我问下${owner}再给您回电话。", faq = true)
        }
        var branches = lines(j["branches"], faq = false)
        if (emergency) {
            branches = branches.filterNot { Regex("guid|instruct|advice|指导").containsMatchIn(it.id + it.whenText) }.map { it.copy(end = false) }
        }
        var faqFinal = faq.map { if (emergency) it.copy(end = false) else it }
        var opening = PhoneScript.tidy(str(j["opening"]))
        var purpose = PhoneScript.tidy(str(j["purpose"]))
        purpose = Regex("家（([^）]+)）门口").replace(purpose) { "家门口，" + it.groupValues[1] }
        if (emergency) {
            purpose = PhoneScript.emergVoice(purpose, "", owner)
            branches = branches.map { it.copy(say = PhoneScript.emergVoice(it.say, it.whenText, owner)) }
            faqFinal = faqFinal.map { it.copy(say = PhoneScript.emergVoice(it.say, it.whenText, owner)) }
        }
        val am = PhoneScript.addrIn(task)
        if (emergency && am.isNotEmpty() && !purpose.contains(am.takeLast(6))) purpose = purpose.trimEnd('。') + "。地址是$am。"
        purpose = PhoneScript.dedupeName(purpose, owner)
        purpose = Regex("[^。]*不念省市[^。]*[。，]?").replace(purpose, "").replace("在在", "在").replace("是是", "是")
        val clean: (PlanLine) -> PlanLine = { it.copy(say = PhoneScript.dedupeName(PhoneScript.secretary(PhoneScript.tidy(it.say)), owner)) }
        branches = branches.map(clean)
        faqFinal = faqFinal.map(clean)
        var cl = PhoneScript.callLines(card, emergency).map { it.copy(say = PhoneScript.secretary(it.say)) }
        if (emergency) cl = cl.map { it.copy(say = PhoneScript.emergVoice(it.say, it.whenText, owner)) }
        val facts = (fj["facts"] as? JsonObject)?.mapValues { (_, v) -> (v as? JsonPrimitive)?.contentOrNull ?: v.toString() }.orEmpty()
        if (opening.isBlank()) opening = quick.opening
        // 开场在接通时已经按代码拼的说了;来意先用代码拼的(已预合成),模型写的合成好后再换(见 adoptPurpose)
        val current = plan ?: quick
        val p = CallPlan(quick.opening, current.purpose, uniq(branches), uniq(faqFinal + cl), facts, ack, fillQ, fillS, scene, emergency,
            altPurpose = purpose.takeIf { it.isNotBlank() && it != current.purpose }.orEmpty())
        plan = p
        this@CallPlanner.branches = p.branches
        log("prep ok scene=$scene emergency=$emergency branches=${p.branches.size} faq=${p.faq.size}")
        p
    }

    // ---- 每轮之后,后台预测下一轮分支 ----
    suspend fun next(): List<PlanLine>? {
        val p = plan ?: return null
        val fq = p.faq.joinToString("\n") { "- " + it.whenText }
        val em = if (p.emergency) "\n\n" + PhoneScript.EMERG_RULE else ""
        val text = runCatching {
            withTimeoutOrNull(NEXT_TIMEOUT_MS) { chat(PhoneScript.NEXT_SYS + persona + em, "任务：$task" + (if (fq.isNotEmpty()) "\n\n常驻问答（已覆盖）：\n$fq" else "") +
                "\n\n通话记录：\n" + transcriptText(transcript.toList()), baseEffort) }
        }.getOrNull()
        val j = parseJson(text) ?: return null
        var b = lines(j["branches"], faq = false)
        if (b.isEmpty()) return null
        b = b.map { it.copy(say = PhoneScript.dedupeName(PhoneScript.secretary(PhoneScript.tidy(it.say)), owner)) }
        if (p.emergency) b = b.map { it.copy(say = PhoneScript.emergVoice(it.say, it.whenText, owner), end = false) }
        branches = uniq(b)
        return branches
    }

    /**
     * 开场白说完对方一直没出声时接着说来意(华为卡 2 VoLTE 接通头二十来秒常常收不到对方声音,
     * 对方其实已经应了)。还在开场阶段才给来意并进入对话阶段;已经过了开场就是 null。
     */
    fun purposeUnprompted(): String? {
        val p = plan ?: return null
        if (stage != "opening") return null
        stage = "talk"
        return p.purpose.takeIf { it.isNotBlank() }
    }

    // ---- 对方说完一句 ----
    suspend fun turn(heard: String): TurnDecision = coroutineScope {
        val p = plan
        val tr = transcript.toList()
        val lastUs = tr.lastOrNull { it.us }?.text.orEmpty()
        val decide = jev
        if (p == null) { stage = "talk"; return@coroutineScope live(heard, null) }
        if (decide == null) {
            // 没配 Jev:开场后对方第一次应声(不是说打错)就直接念来意,其余都现想
            val first = stage == "opening"
            stage = "talk"
            return@coroutineScope if (first && !WRONG_PARTY.containsMatchIn(heard)) TurnDecision.Say(post(p.purpose, heard, live = false), null, "script", "purpose", false, false, null)
            else live(heard, null)
        }
        if (stage == "opening") {
            stage = "talk"
            val r = timedJev("opening", JEV_OPENING_MS) { decide(mapOf("我方刚说" to lastUs, "对方回答" to heard), PhoneScript.OPENING_INTRO, PhoneScript.OPENING_CRITERIA) }
            // Jev 没按时回(12-05 实测一次 6.7 秒)就按没配 Jev 的规矩:不是说打错就直接念来意,不让对方干等
            val right = if (r == null) !WRONG_PARTY.containsMatchIn(heard) else r.first == "right" && r.second >= threshold
            return@coroutineScope if (right) {
                TurnDecision.Say(post(p.purpose, heard, live = false), null, "script", "purpose", false, false, r?.second)
            } else live(heard, null)
        }
        val lastQ = Regex("[？?吗么呢]$").containsMatchIn(lastUs.trim())
        if (PhoneScript.BACKCHANNEL.matches(heard.trim()) && (!lastQ || prevHold)) {
            prevHold = false
            return@coroutineScope TurnDecision.Quiet
        }
        val all = branches + p.faq
        val crit = LinkedHashMap<String, String>()
        val byId = HashMap<String, PlanLine>()
        // 先占住 id,分支不会和它重名(分支名撞上会自动加 _)
        if (focus) crit[PhoneScript.NOISE_ID] = PhoneScript.NOISE_CRITERION
        for (b in all) {
            if (b.whenText.isBlank()) continue
            var id = b.id.replace(Regex("[^A-Za-z0-9_]"), "_").take(40).ifEmpty { "b" }
            while (id in crit) id += "_"
            crit[id] = b.whenText; byId[id] = b
        }
        crit["other"] = PhoneScript.OTHER_CRITERION
        val state = mapOf("任务" to task, "最近对话" to transcriptText(tr.takeLast(6)), "对方刚说" to heard)
        // 合并的一句末尾常带个「嗯」,问句要看去掉应声后的最后一段
        val parts = heard.trim().split(Regex("[\\s，。,.！!；;]+")).filter { it.isNotEmpty() && !PhoneScript.BACKCHANNEL.matches(it) }
        val tail = if (parts.size > 1 && Regex("[？?吗么嘛呢]$|几|什么|哪|多少|怎么|要不要|有没有").containsMatchIn(parts.last())) parts.last() else ""
        val tailJob = if (tail.isNotEmpty()) async { timedJev("tail", JEV_TURN_MS) { decide(state + ("对方刚说" to tail), PhoneScript.TURN_INTRO, crit) } } else null
        // Jev 限时,到点就当没选中,垫话(已预合成)马上播、交给模型现想
        val r = timedJev("turn", JEV_TURN_MS) { decide(state, PhoneScript.TURN_INTRO, crit) }
        val ok = { x: Pair<String, Double>? -> x != null && x.first != "other" && x.second >= threshold }
        var pick: PlanLine? = if (ok(r)) byId[r!!.first] else null
        var prob = r?.second
        var usedTail = false
        val leadOk = tail.isNotEmpty() && Regex("好了|订好|留好|定好|预定|安排好|没问题|可以的").containsMatchIn(parts.dropLast(1).joinToString(""))
        if (tailJob != null) {
            val r2 = tailJob.await()
            if (pick == null && ok(r2)) { pick = byId[r2!!.first]; prob = r2.second; usedTail = pick != null }
        }
        log("jev choice=${r?.first} p=${r?.second} pick=${pick?.id} tail=$tail")
        // 专注开着、整句和尾巴都判成无关的话:不接话(对方问问题时尾巴会选中别的)
        if (focus && pick == null && r != null && r.first == PhoneScript.NOISE_ID && r.second >= threshold &&
            (tailJob == null || tailJob.await()?.first.let { it == null || it == PhoneScript.NOISE_ID || it == "other" }) &&
            !PhoneScript.QUESTION_LIVE.containsMatchIn(heard)) {
            prevHold = false
            log("noise: ignoring \"${heard.take(20)}\"")
            return@coroutineScope TurnDecision.Quiet
        }
        val ackNow = if (pick != null && leadOk && pick.faq) ack else null
        if (pick != null && pick.repeat) {
            val skip = kitTexts + ack + "嗯，好的。"
            val prev = tr.filter { it.us && it.text.isNotEmpty() && it.text !in skip }.map { it.text }
            pick = pick.copy(say = prev.lastOrNull().orEmpty())
        }
        val unknown = { x: String -> Regex("不清楚|确认一下|问下|问一下|回拨|回复您|回电话").containsMatchIn(x) }
        val multi = heard.split(Regex("[，,。？?！!、；;\\s]+|还有|和")).count { it.isNotEmpty() } > 1
        val offer = Regex("\\d|[一二三四五六七八九十两半]点|今天|明天|后天|周[一二三四五六日天]|星期|号").containsMatchIn(heard)
        var reason: String? = null
        if (pick != null && !pick.repeat && pick.faq && unknown(pick.say) && (multi || offer || p.emergency)) {
            reason = "预写答案是「不清楚」，但这句话里有别的内容"; pick = null
        }
        if (p.emergency && Regex("让|先|不要|别|用|保持|按压|躺|坐|捂|开门|关|离开|下楼|接一下|接车").containsMatchIn(heard) && pick?.repeat != true) {
            reason = "紧急电话里对方在指导或安排，要现想复述"; pick = null
        }
        prevHold = pick?.hold == true
        if (pick == null) return@coroutineScope live(heard, reason)
        if (pick.say.isBlank()) return@coroutineScope TurnDecision.Quiet
        TurnDecision.Say(post(pick.say, heard, live = false), ackNow, if (pick.faq) "faq" else "branch", pick.id,
            end = pick.end && !usedTail && tail.isEmpty() && !pick.faq, hold = pick.hold, probability = prob)
    }

    /** 调一次 Jev,限时 [limitMs];超时或出错返回 null,并记下用了多久。 */
    private suspend fun timedJev(what: String, limitMs: Long, call: suspend () -> Pair<String, Double>?): Pair<String, Double>? {
        val t0 = System.currentTimeMillis()
        // 单独起一个协程去等:Jev 的网络调用不一定响应取消,限时要在这边到点就返回,不被它拖住
        val job = jevScope.async { runCatching { call() } }
        val r = withTimeoutOrNull(limitMs) { job.await() }
            ?.onFailure { log("jev $what failed: ${it.message}") }?.getOrNull()
        if (!job.isCompleted) job.cancel()
        log("jev $what ${System.currentTimeMillis() - t0}ms -> ${r?.first ?: "timeout/none"} ${r?.second ?: ""}")
        return r
    }

    private fun live(heard: String, reason: String?): TurnDecision.Live {
        prevHold = false
        val q = PhoneScript.QUESTION_LIVE.containsMatchIn(heard)
        val effort = if (emergency || reason != null) "medium" else baseEffort
        return TurnDecision.Live(if (q) fillQ else fillS, effort, reason)
    }

    /** 选播或现想得到的一句话,播之前的统一处理(测试页 do_turn 末尾那段)。 */
    fun post(say0: String, heard: String, live: Boolean): String {
        var say = say0
        if (say.isBlank()) return say
        val head = task.split("机主资料")[0]
        val am = PhoneScript.addrIn(task)
        val fl = Regex("(\\d+)楼").findAll(am).map { it.groupValues[1] }.toList().ifEmpty { Regex("(\\d+)楼").findAll(head).map { it.groupValues[1] }.toList() }
        val asksAddr = Regex("地点|地址|在哪|哪里|哪儿|什么位置|几栋|几幢").containsMatchIn(heard) && !Regex("人在哪|跑.*哪|往哪|你们现在在哪").containsMatchIn(heard)
        val floorQ = Regex("几楼|楼层|几层").containsMatchIn(heard)
        if (emergency && am.isNotEmpty() && asksAddr && !say.contains(am.takeLast(6))) {
            val rest = Regex("^(?:地点|地址)?(?:是|在)").replaceFirst(Regex("^(?:地点|地址)(?:是|在)[^。]*。?").replaceFirst(say, ""), "")
            say = "在$am" + (if (rest.isNotEmpty()) "，$rest" else "。")
        }
        if (emergency && asksAddr && am.isNotEmpty()) Unit
        else if (emergency && fl.isNotEmpty() && floorQ && Regex("楼层[^。，]*不清楚").containsMatchIn(say)) {
            say = Regex("[，,]?(?:具体)?楼层[^，。]*不清楚[，,]?(?:请(?:直接)?回拨这个号码找他。?)?").replace(say, "").trimEnd('，', ',')
            say = if (say.isNotEmpty()) say.trimEnd('。') + "，" + fl.last() + "楼。" else "在" + fl.last() + "楼。"
        } else if (emergency && fl.isNotEmpty() && floorQ && !Regex("^在?" + fl.last() + "楼").containsMatchIn(say) && say.contains(fl.last() + "楼")) {
            say = "在" + fl.last() + "楼。"
        } else if (emergency && fl.isNotEmpty() && floorQ && !Regex("\\d+楼|[一二三四五六七八九十]+楼").containsMatchIn(say)) {
            say = "在" + fl.last() + "楼。" + Regex("(?:具体)?(?:楼栋)?楼层(?:和|、)?|几楼(?:和|、)?|我都不清楚").replace(say) { if (it.value.contains("都")) "我不清楚" else "" }
        }
        if (!emergency && Regex("问下|问一下|不清楚").containsMatchIn(say)) {
            PhoneScript.timeOk(head, heard)?.let { h ->
                say = if (Regex("师傅|上门|过去").containsMatchIn(heard)) "可以的，${h}点家里有人，麻烦师傅啦。" else "可以的，${h}点没问题。"
            }
        }
        if (emergency && am.isNotEmpty() && say.contains(am.takeLast(6))) {
            say = Regex("[，。]?(?:具体)?(?:几栋几楼|几栋|几楼|楼层|楼栋)(?:和|、)?(?:楼层|楼栋)?[^，。]*不清楚[^。]*。?").replace(say, "。").trimEnd('，')
        }
        if (emergency) say = PhoneScript.emergVoice(say, heard, owner)
        say = PhoneScript.dedupeName(PhoneScript.secretary(say, heard), owner)
        say = Regex("家（([^）]+)）门口").replace(say) { "家门口，" + it.groupValues[1] }
        say = say.replace("在在", "在").replace("是是", "是")
        say = Regex("。[。，,]+").replace(Regex("是手机(?=1\\d{10})").replace(say, "是"), "。")
        return say
    }

    /** 被打断后合并重想的一句会以上一段开头,替换掉记录里那段,不重复记。 */
    fun heard(text: String) = synchronized(transcript) {
        val last = transcript.lastOrNull()
        if (last != null && !last.us && last.text.isNotBlank() && text.startsWith(last.text)) transcript[transcript.size - 1] = Said(false, text)
        else transcript += Said(false, text)
    }
    fun said(text: String) { if (text.isNotBlank()) transcript += Said(true, text) }

    companion object {
        /** 预备计划每一路最多等这么久(低档位 gpt-6.1-terra 实测约 16 秒);开场和来意不等它。 */
        const val PREP_TIMEOUT_MS = 30_000L
        const val NEXT_TIMEOUT_MS = 20_000L
        /** Jev 选句的上限。开场确认没选中也有规矩兜底,给得紧一点;平时选句超了就垫话现想。 */
        const val JEV_OPENING_MS = 1_500L
        const val JEV_TURN_MS = 2_500L
        private val jevScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
        private val WRONG_PARTY = Regex("打错|不是|没有这|哪位找|你找谁|wrong number", RegexOption.IGNORE_CASE)

        fun transcriptText(tr: List<Said>): String = tr.joinToString("\n") { (if (it.us) "我方" else "对方") + "：" + it.text }

        fun parseJson(text: String?): JsonObject? {
            if (text.isNullOrBlank()) return null
            val m = Regex("\\{.*\\}", RegexOption.DOT_MATCHES_ALL).find(text) ?: return null
            return runCatching { Json.parseToJsonElement(m.value) as? JsonObject }.getOrNull()
        }

        private fun str(e: kotlinx.serialization.json.JsonElement?): String = (e as? JsonPrimitive)?.contentOrNull.orEmpty()

        private fun lines(e: kotlinx.serialization.json.JsonElement?, faq: Boolean): List<PlanLine> =
            (e as? JsonArray).orEmpty().mapNotNull { x ->
                val o = x as? JsonObject ?: return@mapNotNull null
                val say = str(o["say"])
                PlanLine(str(o["id"]).ifBlank { "b" }, str(o["when"]).ifBlank { str(o["q"]) }, say,
                    end = (o["end"] as? JsonPrimitive)?.booleanOrNull == true, faq = faq)
            }

        private fun uniq(l: List<PlanLine>): List<PlanLine> {
            val seen = HashSet<String>()
            return l.map { b ->
                var id = b.id.replace(Regex("[^A-Za-z0-9_]"), "_").take(40).ifEmpty { "b" }
                while (!seen.add(id)) id += "_"
                b.copy(id = id)
            }
        }
    }
}
