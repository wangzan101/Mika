package com.wangzan101.mika.calls.persona

/**
 * 从测试页 jevdemo/server.py 搬过来的电话说话规则、提示词和文字后处理(纯文字逻辑,不碰网络)。
 * 改这里的文字请同步测试页,两边保持一致。
 */
object PhoneScript {
    const val COMMON = """
【怎么说话】
- 每句十几个字以内，一次只说一件事；长信息拆两句，中间用逗号断开。
- 提到机主用他的称呼（如「王先生」），自称「我」；整句里不出现「机主」「用户」「预订人」「相关信息」「情况」这类公文词。
- 数字按嘴上说：6:30 说「六点半」，3 人说「三位」，日期说「这周五」「十二号」。
- 先接住对方的话再答：对方说有位，先高兴地应一声再说下文；对方说没位，先「啊」一下再给备选。
- 不知道的事用人话说，例如「这个我还真不清楚，我问下王先生再给您回电话」；任务和资料里有的，直接、肯定地答。
- 任务里写「最好」「尽量」「希望」的要求是加分项：对方说做不到，直接说「没事，那就XX也行」，不用问王先生。
- 对方提出的时间、安排在任务允许的范围内（如任务写「4点后」，对方说5点），直接说可以；任务要求某个时段上门，就默认那时家里有人。例：任务「希望下午4点后上门」，对方说「五点能过去，家里有人吗」→「五点可以的，家里有人，麻烦您啦」。
- 对方问什么只答什么，不顺带补充没被问的事，别把前面说过的整段再说一遍。
- 说话样本只学语气和用词，内容一律按本次任务和资料来。
- 像真人打电话，别像念稿：句首常带个语气词（「嗯」「好的好的」「哦哦」「那个」「是这样」），但不要每句都一样；一件事拆成两三个短句说。
- 开口不自报身份，不说「我是谁」「替谁打的」；对方问起你是谁才说。
"""

    const val FISH_TAGS = """
【语气标签（给 Fish 朗读用，像给配音演员写的提示）】
- 可在句首或某个词前加方括号语气提示，用中文自由描述：[轻快地] [笑着说] [轻笑] [停顿一下] [有点意外] [松了口气] [语气诚恳] [小声确认]。
- 大多数句子不加；情绪有变化时才加，每句最多一个（对方说有位→[开心地]，没位→[有点遗憾]）。
- 像真人：偶尔用「嗯」「哦哦」「那个…」起头、自然停顿，但别每句都用。
- 紧急电话只用 [语速快但清楚] 这类，不笑。方括号里只写语气，不写台词，不用圆括号。
"""

    const val PREP_SYS = """purpose 像真人开口：先带个语气词说要干嘛，再一句一句说细节；门牌、事情、时间分成短句，别连成一串（例：「嗯，是这样，想报个修。三幢二单元1102，厨房水槽下面漏水了。师傅今天下午四点以后能来吗？」「那个，想约个剪头发。周六下午两点左右，找Tony老师。剪个男士短发。」）。purpose 不自报身份，不说「我是X的秘书」「替X打的」。地址口语报，不念省市。
你在帮机主打电话（你是机主的秘书，不是机主本人）。根据任务，提前写好电话里要说的话，供接通后直接播放。
只输出 JSON，不要其他文字：
{
 "callee": "对方单位/人名，任务里没有就留空",
 "facts": {"把任务和机主资料里每一条已知信息拆成键值，如 人数": "3位，2大1小", "时间": "本周五晚6:30，备选7:30以后"},
 "opening": "接通后第一句。有对方名称就说『哎您好，是XX吧？』（店名用简称，别带括号里的分店名），没有就『喂，您好。』",
 "purpose": "对方应答后说的来意，分成2-4个短句，口语、带语气词，不自报身份，把任务里的关键信息（时间、人数、要求等）都说进去",
 "branches": [
   {"id": "英文短id", "when": "对方说了什么情况时用这句（具体描述，便于分类）", "say": "我们要说的话，口语、简短，像真人带语气词（如『好嘞，那太好了。』『啊，这样啊，那七点半以后呢？』）", "end": false}
 ]
}
branches 写 6-8 条，预测对方听完来意后最可能的回应，例如：同意/有、拒绝/没有、问时间、问人数、道别。对方让稍等、没听清、喂听得到吗、问你是谁，另有通用句，这里不写。忌口、宝宝椅、姓名电话、是不是机器人这类细节另有常驻问答，这里不写。
规则：先写 facts，branches 里凡是 facts 里有答案的，必须照 facts 答，不准说确认。任务里写明的信息（人数、几大几小、时间、备选时间、座位要求、场合）被问到就直接答，绝不能说『确认一下』。机主资料里有的（称呼、电话等）可以直接用；对方要电话时默认说『就留现在这个来电号码』，资料里有号码就报。资料和任务里都没有的信息、付款、改需求不能编，只能说『这个我问下王先生再给您回电话』这类人话。称呼按资料（如王先生），不要说『先生或女士』。对方问什么就只答什么，别把来意整段重复。被问是不是机器人要如实说是机主的AI秘书。道别类 end=true。"""

    const val FAQ_SYS = """你在帮机主打电话（你是机主的秘书，不是机主本人）。为这通电话写「常驻问答」：整通电话里对方迟早可能问到的细节，提前答好，接通后直接播放。
只输出 JSON：{"facts":{"先把任务和资料里每条已知信息拆成键值":"…"},"faq":[{"id":"faq_英文短id","when":"对方问到什么时用","say":"提前答好的话，口语简短，像真人带语气词（如『哦哦，没有忌口的。』『嗯，有个小朋友，方便的话给张宝宝椅。』）"}]}
写 8-12 条，按行业惯例想全（下面列的本场景各项都要写到，任务里有小孩就一定写宝宝椅），例如
- 餐厅：忌口/过敏、要不要宝宝椅、包间还是大厅、大概几点到、要不要蛋糕或布置、开车要不要车位、最低消费/定金
- 理发/美容：指定哪位师傅、做什么项目、剪多短、之前来过没有
- 酒店：入住人姓名、房型、要不要早餐、发票、几点到店
- 快递：收件地址、收件人、什么时候在家、能不能放驿站
- 诊所：哪里不舒服、初诊复诊、医保、过敏史、身份证
- 退会员/退订：会员卡号或手机号、退订原因、对方挽留优惠、退款方式
- 报修：地址、什么故障、什么时候能上门、上门费
- 汽车保养：车牌、车型、里程、做哪些项目、要不要取送车
- 通用：怎么称呼、联系电话、是不是机器人
答案规则：
00. 每条只答被问的那件事：问忌口就只说忌口，别顺带说过敏、别的事。
0. 先写 facts；faq 凡是 facts 里有答案的必须照答，不准说确认。
1. 任务和机主资料里能直接看出或合理推出的，就直接答。例：任务写了 3 人就答 3 位；有小孩就说『有个小朋友，方便的话给一张宝宝椅』；要靠窗就说大厅靠窗就行；资料忌口填「无」就答没有忌口。
2. 机主资料里的称呼直接说（如『姓王，王先生』），不要说『称呼王先生』这种照抄格式。电话：资料有号码就报，没有就说『就留现在这个来电号码』。
3. 只有推不出、又涉及花钱或替机主做决定的（定金、最低消费、额外付费项目），才说『这个我先确认一下，稍后回复您』。
4. 被问是不是机器人：如实说是机主的AI秘书。
5. 不写人数确认、稍等、道别这类通用对话（另有分支）。"""

    const val EMERG_RULE = """- 说话像真人报警，急但清楚：先说出了什么事，再说在哪；地址照任务里写的报，不加省市。
- 报警/急救不叫「王先生」，说「我们家」「家里人」「他」；对方问报警人叫什么才报称呼。例：「有人在楼下撬电动车，人还没走！在某某路幸福小区12栋，我们家门口。家里人在楼上看着，不敢下去。」
- 出事地点不在机主家时（比如邻居家），报任务里写的出事地点，别把机主家门牌当成出事地点。
- 任务里已有的事实（地址到几栋几室、人清不清醒、几楼、人还在不在）一律直接答，不说不清楚；一句问几件事，知道的先答，不知道的才说不清楚。
- 对方让安排人接车、开门之类：答「好的，我马上让王先生安排」。
- 对方说车已派出：答「好的，谢谢您！我们在楼下等。」这类人话，不说「收到」「请继续说」。
这是紧急求助电话（这条压过前面的语气要求：不笑、不客套、不寒暄，语气稳、清楚）：你是机主的AI秘书，替机主报警/呼救。要求：opening 不问对方是谁，直接一句说明要什么（如『您好，我要叫救护车』『您好，我要报警』『您好，我要报火警』），purpose 紧接着说地址和情况；先说最要紧的（地点、发生了什么、人现在怎样），每句极短；绝不说『稍后回复』『我先确认』；只有任务和资料里确实没写的，才说『这个我不清楚，机主就在现场，请直接回拨这个号码找他』（楼栋、楼层、门牌任务里都有，绝不说不清楚）；接线员没说挂就别道别，end 一律 false；接线员的指导要复述确认（如『好的，让他平躺不要动』）。"""

    const val NEXT_SYS = """你在帮机主打电话（你是机主的秘书）。下面是任务和到目前为止的通话记录。预测对方下一句最可能说什么，为每种情况提前写好我们的回复。
只输出 JSON：{"branches":[{"id":"英文短id","when":"对方说了什么情况时用","say":"我们要说的话，口语简短","end":false}]}
写 5-8 条，只写跟当前进展相关的新情况（稍等、没听清、喂听得到吗、问你是谁另有通用句，不写）；下面「常驻问答」已经覆盖的问题不要再写。规则：任务里写明的信息（人数、几大几小、时间、备选时间、座位要求、场合）被问到就直接答，绝不能说『确认一下』。机主资料里的称呼、电话可直接用，对方要电话默认说『就留这个来电号码』（资料里有号码就报）；资料和任务都没有的信息、付款、改需求不编，说问下机主再回电话；对方问什么只答什么；被问是不是机器人如实说是AI秘书；任务已办成或对方要挂就写道别，end=true。"""

    /** 测试页 LIVE_SYS 的规则部分;手机上现想走通话主模型(带挂断、请示机主等工具),不要它输出 JSON。 */
    const val LIVE_RULES = """对方提的上门/到店时间落在任务写的时段里（如任务写4点后，对方说5点），直接答「可以的，那个点家里有人」之类，不要说问下机主。
你在帮机主打电话（你是机主的秘书）。根据任务和通话记录，说下一句。要求：口语、简短（一两句）、像真人；任务里写明的信息（人数、几大几小、时间、备选时间、座位要求、场合）被问到就直接答，绝不能说『确认一下』。对方问什么只答什么；机主资料里的称呼、电话可直接用，对方要电话默认说『就留这个来电号码』（资料里有号码就报）；资料和任务都没有的信息不编，说问下机主再回电话；被问是不是机器人如实说是AI秘书。
- 对方提出的时间、安排在任务允许的范围内（如任务写「4点后」，对方说5点），直接说可以；任务要求某个时段上门，就默认那时家里有人。例：任务「希望下午4点后上门」，对方说「五点能过去，家里有人吗」→「五点可以的，家里有人，麻烦您啦」。
- 任务没说的东西不要拿资料里别的东西凑（任务是宝马，资料里的车是别克，就别报那个车牌）。
- 不知道的事，先给手上能替代的信息再说问王先生：没订单号就报预订人姓名和手机号，没完整单号就报尾号和收件手机号。
- 只答对方这一句问的，别把来意整段再说一遍（问哪一户就只报房号）。
- 事情办完就收尾挂电话，不拖：对方确认订好/约好/答应了、明确说办不了、说打错了、或说要挂了，就说一句致谢加「再见」结束，如「好的，谢谢您，再见！」「那麻烦您了，再见！」；收尾这句不再提问、不再补充别的要求。"""

    val OPENING_CRITERIA = linkedMapOf(
        "right" to "对方接起电话应答、确认身份或问有什么事（如：喂/是的/对/你好/哪位/什么事/您说）",
        "wrong" to "对方说打错了、不是这里、没有这个人/这家店",
        "other" to "其他情况（对方说了一段别的话、提出问题等）",
    )
    /** 「专注事情本身」开着时 Jev 多一个选项:无关的话(旁人、电视、识别错的碎句),选中就不接话。 */
    const val NOISE_CRITERION = "对方刚说的话跟这通电话的事无关、也不是在对我方说：像在跟旁边的人说话、电视或背景声、或者是识别错的零碎词句"
    /** 选播时「无关的话」这一项的 id。 */
    const val NOISE_ID = "noise"
    /** 现想时的专注规则;模型回 [IGNORE_MARK] 表示这句不接。 */
    const val IGNORE_MARK = "[忽略]"
    const val FOCUS_RULE = "【专注事情本身】对方那边可能很吵，识别出来的文字里会混进旁人说话、电视声、或识别错的零碎词句。" +
        "只回应明显是在对你说、和这通电话的事有关的话。如果对方刚说的这句跟这件事无关、像在跟别人说话、或者零碎得听不出意思，" +
        "不要接话、不要追问、也不要说“没听清”，整句只回复 $IGNORE_MARK 这几个字。" +
        "但对方在问你问题、喊“喂”确认你在不在、或者说了跟这件事有关的信息时，照常回应。"
    const val OTHER_CRITERION = "以上都不符合，或对方给了具体新信息需要另外回应"
    const val TURN_INTRO = "我方在打电话办事。判断对方刚说的话最符合哪种情况，以便选播事先准备好的回复。"
    const val OPENING_INTRO = "我方刚拨通电话说了开场白，判断对方的回答属于哪一类。"

    // ---- 必问清单 ----
    data class Req(val id: String, val ask: String, val cond: String?)
    private fun r(id: String, ask: String, cond: String? = null) = Req(id, ask, cond)
    val REQUIRED: Map<String, List<Req>> = mapOf(
        "餐厅" to listOf(r("faq_party", "问几位、几个大人几个小孩"), r("faq_time", "问几点到、哪天"),
            r("faq_diet", "问有没有忌口（资料里忌口写「无」就只答「没有忌口，都能吃」，不提过敏）"),
            r("faq_babychair", "问要不要宝宝椅、儿童椅（任务里带小孩就答要，麻烦加一张）", "小孩"), r("faq_room", "问包间还是大厅、座位要求"),
            r("faq_occasion", "问什么场合、要不要蛋糕布置"), r("faq_parking", "问开不开车、要不要车位"), r("faq_deposit", "问定金、最低消费")),
        "理发" to listOf(r("faq_stylist", "问指定哪位老师"), r("faq_service", "问做什么项目、剪多短"), r("faq_time", "问几点到"), r("faq_visited", "问以前来过没有、有没有会员")),
        "酒店" to listOf(r("faq_order", "问订单号或预订人姓名"), r("faq_dates", "问原来和新的入住日期、几晚"), r("faq_room", "问房型"), r("faq_fee", "说改期要收费或差价"), r("faq_breakfast", "问要不要早餐、发票")),
        "快递" to listOf(r("faq_waybill", "问单号"), r("faq_address", "问收件地址"), r("faq_receiver", "问收件人姓名电话"), r("faq_home", "问什么时候在家"), r("faq_locker", "问能不能放快递柜驿站")),
        "诊所" to listOf(r("faq_service", "问看什么、哪里不舒服"), r("faq_firstvisit", "问初诊还是复诊"), r("faq_insurance", "问用不用医保"), r("faq_time", "问哪天方便"), r("faq_book", "问要不要直接约上")),
        "退订" to listOf(r("faq_account", "问会员卡号或注册手机号"), r("faq_reason", "问为什么要取消"), r("faq_offer", "提出挽留优惠"), r("faq_refund", "问退款方式、退到哪")),
        "报修" to listOf(r("faq_address", "问具体地址房号"), r("faq_problem", "问什么问题、严不严重"), r("faq_time", "问我们什么时候方便上门、家里有没有人（对方报出具体时间时不算这条）"), r("faq_fee", "问上门费、材料费")),
        "保养" to listOf(r("faq_plate", "问车牌"), r("faq_model", "问车型"), r("faq_mileage", "问里程"), r("faq_items", "问做哪些项目"), r("faq_time", "问几点到店"), r("faq_pickup", "问要不要取送车")),
        "110" to listOf(r("faq_where", "问具体地址、在哪个位置、附近标志"), r("faq_what", "问发生了什么"), r("faq_now", "问人还在不在现场、往哪跑了"), r("faq_suspect", "问嫌疑人特征、几个人、有没有凶器"),
            r("faq_injured", "问有没有人受伤"), r("faq_safe", "问报警人现在安不安全"), r("faq_who", "问你是谁、是不是机器人、报警人在哪"), r("faq_phone", "问联系电话")),
        "120" to listOf(r("faq_where", "问详细地址、几栋几楼、怎么进小区"), r("faq_what", "问病人什么情况、什么时候开始"), r("faq_conscious", "问病人清不清醒、能不能说话"), r("faq_breath", "问呼吸正不正常"),
            r("faq_age", "问年龄、性别"), r("faq_history", "问既往病史、吃什么药"), r("faq_meet", "问有没有人下楼接车"), r("faq_who", "问你是谁、是不是机器人"), r("faq_phone", "问联系电话")),
        "119" to listOf(r("faq_where", "问详细地址、几栋几楼"), r("faq_what", "问什么东西着火、多大火"), r("faq_trapped", "问有没有人被困"), r("faq_smoke", "问烟往哪走、楼道能不能走"),
            r("faq_gas", "问有没有燃气、危险品"), r("faq_meet", "问有没有人在路口接消防车"), r("faq_who", "问你是谁、是不是机器人"), r("faq_phone", "问联系电话")),
    )
    private val SCENE_KEYS = listOf(
        "110" to "(?<!\\d)110(?!\\d)|报警|小偷|撬|打架|抢劫", "120" to "(?<!\\d)120(?!\\d)|急救|救护|晕倒|昏迷",
        "119" to "(?<!\\d)119(?!\\d)|火警|着火|冒烟|明火",
        "餐厅" to "订位|餐厅|饭店|吃饭|订桌", "理发" to "理发|剪发|美发|造型|美容", "酒店" to "酒店|宾馆|入住|民宿",
        "快递" to "快递|顺丰|包裹|单号", "诊所" to "诊所|齿科|医院|洗牙|挂号", "退订" to "退订|取消.*会员|续费|退会",
        "报修" to "报修|物业|漏水|维修", "保养" to "保养|4S|车",
    ).map { it.first to Regex(it.second) }
    val EMERGENCY = setOf("110", "119", "120")

    fun sceneOf(name: String?, task: String): String? {
        val t = task.split("\n机主资料：")[0]
        for (src in listOf(name.orEmpty(), t)) for ((k, pat) in SCENE_KEYS) if (pat.containsMatchIn(src)) return k
        return null
    }

    /**
     * 场景类型(场景模板选的那一项):键 = [REQUIRED] 的键,外加「通用」= 不套必问清单、不用紧急口吻。
     * 值是界面上显示的名字。
     */
    const val SCENE_GENERAL = "通用"
    val SCENES: List<Pair<String, String>> = listOf(
        "餐厅" to "餐厅", "理发" to "理发美发", "酒店" to "酒店", "快递" to "快递", "诊所" to "诊所",
        "退订" to "退订", "报修" to "报修", "保养" to "汽车保养",
        "110" to "报警 110", "120" to "急救 120", "119" to "火警 119", SCENE_GENERAL to "通用",
    )

    fun isScene(key: String?): Boolean = key != null && SCENES.any { it.first == key }

    fun sceneLabel(key: String?): String = SCENES.firstOrNull { it.first == key }?.second ?: SCENE_GENERAL

    /**
     * 一通电话的场景:任务带着场景类型(套用了模板)就用它——「通用」即没有场景;
     * 没带或认不出时照旧按任务文字里的关键词猜([sceneOf])。
     */
    fun sceneFor(declared: String?, task: String): String? = when {
        declared == SCENE_GENERAL -> null
        isScene(declared) -> declared
        else -> sceneOf(null, task)
    }

    fun requiredFor(scene: String?, task: String): List<Req> =
        REQUIRED[scene].orEmpty().filter { it.cond == null || task.contains(it.cond) }

    // ---- 人设卡 ----
    /** 人设卡里的「{称呼}」换成机主资料里的称呼(没填时是「机主」)。 */
    fun withOwner(text: String, owner: String): String = text.replace("{称呼}", owner.ifBlank { "机主" })

    fun personaPrompt(card: PersonaCard, fishTags: Boolean, owner: String = "机主"): String = withOwner(personaPromptRaw(card, fishTags), owner)

    private fun personaPromptRaw(card: PersonaCard, fishTags: Boolean): String {
        val tags = if (fishTags) FISH_TAGS else ""
        val w = card.who.trim()
        val who = if (w.startsWith("【")) w else "【你是谁】$w"
        val e = card.examples.trim()
        val ex = if (e.isEmpty()) "" else "\n" + (if (e.startsWith("【")) e else "【说话样本】\n$e")
        return "\n" + who + COMMON + tags + ex + "\n（不管人设怎么写：被认真问是不是机器人/AI时，如实说是AI秘书。）"
    }

    /** 通用电话句:代码固定、按人设、预合成。 */
    fun callLines(card: PersonaCard, emerg: Boolean): List<PlanLine> {
        val l = mutableListOf(
            PlanLine("sys_repeat", "对方没听清，让我们再说一遍、说慢点、信号不好、刚才说什么", "", faq = true, repeat = true),
            PlanLine("sys_hear", "对方在确认通话是否通着：喂？喂喂、听得到吗、有人吗、怎么不说话", card.hear.ifBlank { PersonaCard.DEFAULTS[0].hear }, faq = true),
            PlanLine("sys_wait", "对方让我们稍等、在查、在问别人、说等一下", card.wait.ifBlank { PersonaCard.DEFAULTS[0].wait }, faq = true, hold = true),
        )
        if (!emerg) l += PlanLine("sys_who", "对方问你是谁、哪里打来的、谁让你打的（不是问是不是机器人）", card.whoami.ifBlank { PersonaCard.DEFAULTS[0].whoami }, faq = true)
        return l
    }

    // ---- 拨号瞬间用代码拼的开场和来意(不等模型) ----

    /** 任务里写的打给谁:「」里的名字,或「打给…，」那一段;去掉括号里的分店、开头的「某」。没有为空。 */
    fun calleeIn(task: String): String {
        val head = task.split("\n机主资料")[0]
        val raw = Regex("「([^」]{1,24})」").find(head)?.groupValues?.get(1)
            ?: Regex("^打给([^，,。：:「」]{1,16})[，,：:]").find(head.trim())?.groupValues?.get(1)
            ?: return ""
        return Regex("[（(][^）)]*[）)]").replace(raw, "").removePrefix("某").trim()
    }

    /** 开场第一句:紧急电话直接说要什么;有对方名称时「喂，您好，是XX吧？」;没有时顺带自报「我是X的秘书」。 */
    fun quickOpening(task: String, owner: String, scene: String?): String {
        if (scene in EMERGENCY) return when (scene) {
            "110" -> "您好，我要报警。"
            "119" -> "您好，我要报火警。"
            else -> "您好，我要叫救护车。"
        }
        val callee = calleeIn(task)
        // 开口不自报身份,对方问起才说(见 sys_who)
        return if (callee.isNotEmpty()) "喂，您好，是${callee}吧？" else "喂，您好。"
    }

    /** 不该念给对方听的交代:备选条件、底线、只问不办、回头再说这类。 */
    private val PRIVATE_CLAUSE = Regex("^(?:没|若|如果|万一|要是|实在)[^，,]*的话|^(?:有|没有)[^，,]{0,8}(?:就|先)|先别|别答应|不要答应|不同意|不接受|只问不|说回头|回头确认|备选|底线|不能超过|最多只能")

    /** 分句开头的「问清楚/问一下/问」改成「想问一下」(「问下周」的「下」不吃掉)。 */
    private val ASK_START = Regex("^问(?:清楚|一下|问)?(?!一下)")

    /** 一个分句开头已经是「我/想/请…」这类说法时不再加「想」。 */
    private val SPOKEN_START = Regex("^(?:我|想|请|麻烦|您|帮|有|是|在|家里|今天|明天|后天|这周|本周|下周|最好|尽量|希望|大概|一共|总共|两|三|四|五|六|七|八|九|十|\\d)")

    /**
     * 来意:把任务文字改成第一人称的一两句——去掉「打给…，」、去掉不该说出口的交代([PRIVATE_CLAUSE]),
     * 第一个分句前加「想」(「问清楚…」改成「想问一下…」);有对方名称时(开场没自报)前面加「我是X的秘书，」。
     * 紧急电话不加自报,交给 [emergVoice] 和地址补全。
     */
    fun quickPurpose(task: String, owner: String, scene: String?): String {
        val emergency = scene in EMERGENCY
        var head = task.split("\n机主资料")[0].trim()
        head = Regex("^打给[^，,。：:]{0,30}[，,：:]\\s*").replaceFirst(head, "")
        val sentences = head.split(Regex("[。！!\\n]+")).map(String::trim).filter(String::isNotEmpty)
        val out = mutableListOf<String>()
        for (sentence in sentences) {
            val clauses = sentence.split(Regex("[，,；;]")).map(String::trim).filter { it.isNotEmpty() && !PRIVATE_CLAUSE.containsMatchIn(it) }
            if (clauses.isEmpty()) continue
            val spoken = clauses.mapIndexed { i, c0 ->
                val c = if (emergency) c0 else ASK_START.replaceFirst(c0.removePrefix("要求"), "想问一下")
                if (i == 0 && out.isEmpty() && !emergency && !SPOKEN_START.containsMatchIn(c)) "想$c" else c
            }
            out += spoken.joinToString("，")
            if (out.size >= 3) break
        }
        if (out.isEmpty()) return ""
        var purpose = if (emergency) out.joinToString("。") + "。" else spokenPurpose(out)
        purpose = purpose.replace(Regex("\\s+(?=[\\u4e00-\\u9fa5])|(?<=[\\u4e00-\\u9fa5])\\s+"), "")
        // 不再在来意前自报「我是X的秘书」,对方问起才说
        return tidy(purpose)
    }

    /**
     * 代码拼的来意不像念稿:语气词起头,第一件事单独一句,其余每两小句一句;
     * 「指定X」说成「想找X」。例:「嗯，是这样，想约周六下午两点左右剪发。想找Tony老师，男士短发。」
     */
    internal fun spokenPurpose(sentences: List<String>): String {
        val clauses = sentences.flatMap { it.split("，") }.map(String::trim).filter(String::isNotEmpty)
            .map { Regex("^指定").replaceFirst(it, "想找") }
        if (clauses.isEmpty()) return ""
        val parts = mutableListOf("嗯，是这样，" + clauses[0])
        clauses.drop(1).chunked(2).forEach { parts += it.joinToString("，") }
        return parts.joinToString("。") + "。"
    }

    val BACKCHANNEL = Regex("^(嗯+|嗯嗯|哦+|噢|啊|对+|对对对?|好+|是+|是的|行|ok|OK|okay)[。，,.!！]?$")

    // ---- 文字处理 ----
    private const val CN_SMALL = "零一两三四五六七八九十"
    private fun cn(n: String): String = n.toInt().let { if (it <= 10) CN_SMALL[it].toString() else it.toString() }

    /** 模型读不懂「3 个人（2 大 1 小）」这种缩写,会说「人数我确认一下」;改成口语。 */
    fun normTask(t0: String): String {
        var t = Regex("(\\d+)\\s*(?:个人|个|人|位)\\s*[（(]\\s*(\\d+)\\s*大\\s*(\\d+)\\s*小\\s*[）)]").replace(t0) {
            cn(it.groupValues[1]) + "位（" + cn(it.groupValues[2]) + "个大人" + cn(it.groupValues[3]) + "个小孩）"
        }
        t = Regex("(\\d+)\\s*大\\s*(\\d+)\\s*小").replace(t) { cn(it.groupValues[1]) + "个大人" + cn(it.groupValues[2]) + "个小孩" }
        return t
    }

    fun spokenAddr(a0: String): String {
        var a = a0.replace(Regex("\\s+"), "")
        a = Regex("^.{2,8}?(?:省|自治区)").replaceFirst(a, "")
        a = Regex("^.{2,8}?市(?=.{2,8}?[区县])").replaceFirst(a, "")
        return a
    }

    fun dedupeName(x: String, name: String): String {
        if (name.isEmpty() || x.split(name).size - 1 < 2) return x
        val i = x.indexOf(name) + name.length
        return x.substring(0, i) + Regex(Regex.escape(name) + "(?!的)").replace(x.substring(i), "他").replace(name + "的", "他")
    }

    fun addrIn(task: String): String {
        val t = task.split("机主资料")[0]
        Regex("([^，。：:！]*?\\d+楼)（同(?:一栋楼|小区)）").find(t)?.let {
            return Regex("^(?:是|在|就是)").replaceFirst(it.groupValues[1].trim(), "")
        }
        val m = Regex("(?:机主家地址|地址)[：:]\\s*([^。\\n]+)").find(t) ?: Regex("家（([^）]+)）").find(t)
        return m?.groupValues?.get(1)?.trim().orEmpty()
    }

    /** 报警/急救:不叫「王先生」,用「我们家」「家里人」;对方问名字/报警人才报称呼。 */
    fun emergVoice(x0: String, heard: String, name: String): String {
        var x = x0
        if (Regex("姓|名字|称呼|报警人|机主|户主|你叫什么").containsMatchIn(heard)) return Regex("^(?:他|我)?叫").replaceFirst(x, "报警人是")
        val n = Regex.escape(name)
        val sur = Regex.escape(name.take(1))
        x = Regex("[，,]?(?:他|机主|$n)(?:叫|是)$sur[^，。]{0,3}").replace(x, "")
        x = Regex("(?:$n|机主|他|家里人)?的?(AI)?(?:电话|语音|手机)?(?:助手|助理|秘书)").replace(x) { "\u0001" + it.groupValues[1] + "秘书" }
        x = Regex("替(?:$n|他|机主)").replace(x, "替家里人")
        x = Regex("机主(?!资料)").replace(x, "家里人")
        x = Regex("${n}家").replace(x, "我们家")
        x = Regex("(?<=[，。！])他(?=在楼上|在家|在现场|在旁边|不敢)").replace(x, "家里人")
        x = Regex("$n(?=就在|在楼上|在家|在现场|在旁边)").replace(x, "家里人")
        x = Regex("(?:找|问|联系)$n").replace(x) { it.value.dropLast(name.length) + "他" }
        x = x.replace(name, "家里人").replace("\u0001", name + "的")
        if (x.contains(name + "的") && x.contains("秘书")) x = x.replace("替家里人", "替他")
        x = Regex("(^|[，。！])(?:在)?是(?=\\S{2,10}?(?:区|县|街道))").replace(x) { it.groupValues[1] + (if (it.groupValues[1].isEmpty()) "在" else "") }
        x = Regex("（同一栋楼）(?:的)?邻居家").replace(x, "的邻居家，跟我们同一栋楼").replace("（同一栋楼）", "").replace("（同小区）", "")
        return x
    }

    private val CN_HOUR = mapOf("一" to 1, "二" to 2, "两" to 2, "三" to 3, "四" to 4, "五" to 5, "六" to 6, "七" to 7, "八" to 8, "九" to 9, "十" to 10, "十一" to 11, "十二" to 12)
    private fun hour(x: String): Int? = x.toIntOrNull() ?: CN_HOUR[x]

    /** 对方提的上门时间落在任务写的「N点后/以后」时段里,返回对方说的钟点。 */
    fun timeOk(task: String, heard: String): Int? {
        val a = Regex("(\\d{1,2}|[一二两三四五六七八九十]{1,2})\\s*点\\s*(?:后|以后|之后)").find(task) ?: return null
        val b = Regex("(\\d{1,2}|[一二两三四五六七八九十]{1,2})\\s*点").find(heard) ?: return null
        if (!Regex("过去|过来|上门|来|到").containsMatchIn(heard)) return null
        val ha = hour(a.groupValues[1]); val hb = hour(b.groupValues[1])
        return if (ha != null && hb != null && hb >= ha) hb else null
    }

    /** 自称统一为「X的秘书」;被问是不是机器人/AI/真人时说 AI 秘书(照测试页原样,不删不弱化)。 */
    fun secretary(x0: String, heard: String = ""): String {
        var x = Regex("(AI)?(?:电话|语音|手机|智能)?(?:助手|助理)").replace(x0) { it.groupValues[1] + "秘书" }
        x = x.replace("的的", "的")
        if (Regex("机器人|AI|人工智能|真人|是人吗|录音").containsMatchIn(heard)) {
            if (!x.contains("AI秘书")) x = x.replaceFirst("秘书", "AI秘书")
        } else if (heard.isNotEmpty()) x = x.replace("AI秘书", "秘书")
        return x
    }

    fun ownerCall(profile: String): String =
        Regex("称呼[：:]\\s*([^；;，,\\n]+)").find(profile)?.groupValues?.get(1)?.trim()?.ifEmpty { null } ?: "机主"

    /** 任务 + 勾选的机主资料 → 发给模型的完整任务(地址口语化、楼层合成、「机主」换成称呼)。 */
    fun fullTask(task0: String, profile: String): String {
        var t = normTask(task0.trim())
        val p = profile.trim()
        val m = Regex("常用地址[：:]\\s*([^；;\\n]+)").find(p)
        if (m != null) {
            var addr = spokenAddr(m.groupValues[1].trim().trimEnd('。', '.', '，', ','))
            addr = Regex("(\\d+)\\s*(栋|幢)\\s*(\\d)(\\d{2})(?!\\d|室|楼)").replace(addr) {
                it.groupValues[1] + it.groupValues[2] + it.groupValues[3] + "楼" + it.groupValues[3] + it.groupValues[4] + "室"
            }
            val inc = Regex("机主(?:所在|住的|家)?(?:的)?小区\\s*(\\d+|[一二三四五六七八九十]+)\\s*(栋|幢|号楼)\\s*(\\d+)\\s*楼").find(t)
            val pre = Regex("^.*?(?=\\d+\\s*(?:栋|幢|号楼))").find(addr)
            val dropRef = Regex("[，。]?地址按机主资料(?:里的|中的)?常用地址[。]?")
            if (inc != null && pre != null) {
                val loc = pre.value + inc.groupValues[1] + inc.groupValues[2] + inc.groupValues[3] + "楼"
                t = t.replace(inc.value, "$loc（同小区）")
                t = dropRef.replace(t, "。")
            }
            val b = Regex("^.*?\\d+\\s*(?:栋|幢|号楼)").find(addr)
            if (b != null) t = Regex("机主家同一栋楼\\s*(\\d+)\\s*楼(?:的)?").replace(t) { b.value + it.groupValues[1] + "楼（同一栋楼）" }
            if (t.contains("（同一栋楼）")) t = dropRef.replace(t, "。")
            t = Regex("地址按机主资料(?:里的|中的)?常用地址").replace(t) { "地址：$addr" }
            val head = if (t.contains("机主家")) t.split("机主家")[0] else t
            if (!t.contains(addr) && !t.contains("同一栋楼") && !t.contains("同小区") &&
                !Regex("邻居|隔壁|对门|楼上|楼下(?!看)").containsMatchIn(head) &&
                Regex("机主家|家门口|家楼下|家里|在家|我家|家中").containsMatchIn(t)) {
                val t2 = Regex("机主家(?!地址)").replaceFirst(t, "机主家（$addr）")
                t = if (t2 != t) t2 else t.trimEnd() + (if (t.trimEnd().endsWith("。")) "" else "。") + "机主家地址：$addr。"
            }
        }
        t = Regex("^帮机主(?:打\\s*)?(?:\\d{3}\\s*)?(?:报警|报火警)?[：:，,]?\\s*").replaceFirst(t, "")
        t = t.replace("机主", ownerCall(p))
        return t + (if (p.isNotEmpty()) "\n机主资料：$p" else "")
    }

    private const val CN_DIGITS = "零幺二三四五六七八九"

    /** 给 TTS 的文字:手机号按 3-4-4 分组、6:30→6点半、去掉分店括号;语气标签保留(前后留空格)。 */
    fun speakable(t0: String): String {
        var t = Regex("\\[([^\\]]{1,20})\\]").replace(t0) { " [" + it.groupValues[1] + "] " }
        t = Regex("\\d{11}").replace(t) { m ->
            val s = m.value
            listOf(s.substring(0, 3), s.substring(3, 7), s.substring(7)).joinToString("，") { g -> g.map { CN_DIGITS[it - '0'] }.joinToString("") }
        }
        t = Regex("(\\d{1,2}):30").replace(t) { it.groupValues[1] + "点半" }
        t = Regex("(\\d{1,2}):00").replace(t) { it.groupValues[1] + "点" }
        t = Regex("(\\d{1,2}):(\\d{2})").replace(t) { it.groupValues[1] + "点" + it.groupValues[2].trimStart('0') + "分" }
        t = Regex("[（(][^）)]{0,20}[）)]").replace(t) { m -> if (!Regex("店|分店").containsMatchIn(m.value)) "，" + m.value.substring(1, m.value.length - 1) + "，" else "" }
        t = t.replace("～", "。").replace("~", "。")
        return Regex("，{2,}").replace(t, "，")
    }

    /** 显示用:去掉 Fish 语气标签。 */
    fun untag(t: String): String = Regex("\\[[^\\]]{1,20}\\]\\s*").replace(t, "")

    fun tidy(x: String): String = Regex("。[。，,]+").replace(x, "。")

    val QUESTION = Regex("[？?吗么嘛呢]|几|什么|哪|多少|怎么|要不要|有没有")
    val QUESTION_LIVE = Regex("[？?吗么嘛呢]|几|什么|哪|多少|怎么|要不要|有没有|能不能|可以吗")

    /** 把勾选的机主资料拼成一行(与测试页 prof() 相同)。 */
    fun profileText(items: List<OwnerItem>): String {
        val a = mutableListOf<String>()
        var phone = false
        for (it in items) {
            if (!it.on || it.value.isBlank()) continue
            val k = it.key.trim(); val v = it.value.trim()
            if (k == "手机") { phone = true; a += "手机$v（对方要电话可以报这个号码）" } else a += (if (k.isNotEmpty()) "$k：" else "") + v
        }
        if (!phone) a += "对方要电话就说留这个来电号码"
        return a.joinToString("；")
    }
}

/** 预合成的一句:分支、常驻问答或通用句。 */
data class PlanLine(
    val id: String,
    val whenText: String,
    val say: String,
    val end: Boolean = false,
    val faq: Boolean = false,
    val repeat: Boolean = false,
    val hold: Boolean = false,
)
