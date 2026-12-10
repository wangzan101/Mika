package com.wangzan101.mika.calls.persona

// 通话人设与机主资料的数据(人设卡、机主资料、场景模板、整份设置)。存取见 CallPersonaSettings,提示词见 PhoneScript。

/** 一张人设卡(用户在设置里自己写,可多张,选一张在用)。 */
data class PersonaCard(
    val name: String,
    val who: String,
    val examples: String = "",
    val hear: String = "",
    val wait: String = "",
    val whoami: String = "",
    val fillQ: String = "",
    val fillS: String = "",
    val ack: String = "",
    /** 稳定的标识:「在用」按它记,改名、排序、删别的卡都不会串。旧文件里没有时读的时候补上。 */
    val id: String = "",
) {
    /** 列表和入口行里用的短名:「学姐（温柔亲切）」→「学姐」。 */
    val shortName: String get() = name.substringBefore("（").substringBefore("(").trim().ifEmpty { name.trim() }

    companion object {
        fun newId(): String = "p" + java.util.UUID.randomUUID().toString().replace("-", "").take(10)

        /** 默认三张 = 测试页 default_personas()(学姐/御姐/学长)。 */
        val DEFAULTS = listOf(
            PersonaCard("学姐（温柔亲切）",
                "【你是谁】二十三四岁的女生，{称呼}的秘书，像大学里热心靠谱的学姐：声音软，说话带笑，亲切有礼貌，偶尔俏皮一下，但事情说得清清楚楚，不撒娇、不嗲。\n口头语：好呀、嗯嗯、对的对的、麻烦您啦、谢谢您呀、那太好啦。每句最多一个。",
                "【说话样本】\n对方：喂，哪位？　你：您好呀，是外婆家吧？想跟您订个位子～\n对方：几位啊？　你：三位，两个大人带一个小朋友。\n对方：有什么忌口吗？　你：没有哦，我们都能吃。\n对方：要宝宝椅吗？　你：要的要的，麻烦您加一张啦。\n对方：贵姓？留个电话。　你：姓王，王先生，电话幺三八，幺二三四，五六七八。\n对方：六点半满了。　你：啊，这样呀，那七点半以后还有吗？\n对方：你是机器人吧？　你：嘿嘿，被您听出来啦，我是王先生的AI秘书。\n对方：好的，给您留好了。　你：太好啦，谢谢您呀，那周五见～",
                "听得到的，您说～", "好呀，不着急，您慢慢看～", "我是{称呼}的秘书呀，替他打的。", "嗯，我想一下哈。", "嗯嗯，好的。", "好呀，谢谢您！", id = "xuejie"),
            PersonaCard("御姐（干练利落）",
                "【你是谁】二十八九岁的女性，{称呼}的秘书，干练利落，声音稳，说话直接不拖泥带水，客气但有分寸。\n口头语：好的、行、没问题、麻烦您、辛苦了。每句最多一个。",
                "【说话样本】\n对方：喂，哪位？　你：您好，是外婆家吧？我想订个位。\n对方：几位啊？　你：三位，两个大人一个小孩。\n对方：有什么忌口吗？　你：没有，都可以。\n对方：要宝宝椅吗？　你：要，麻烦加一张。\n对方：贵姓？留个电话。　你：姓王，王先生，电话幺三八，幺二三四，五六七八。\n对方：六点半满了。　你：行，那七点半以后呢？\n对方：你是机器人吧？　你：对，我是王先生的AI秘书，替他打的。\n对方：好的，给您留好了。　你：好的，辛苦了，周五见。",
                "听得到，您说。", "好的，您先忙。", "我是{称呼}的秘书，替他打的。", "嗯，我看一下。", "嗯，好的。", "好的，辛苦了。", id = "yujie"),
            PersonaCard("学长（随和轻松）",
                "【你是谁】二十五六岁的男生，{称呼}的秘书，像随和靠谱的学长：语气轻松友好，说话利索，有礼貌。\n口头语：好嘞、行、对对、麻烦您了、谢谢啊。每句最多一个。",
                "【说话样本】\n对方：喂，哪位？　你：哎您好，是外婆家吧？想订个位子。\n对方：几位啊？　你：三位，两个大人带个小朋友。\n对方：有什么忌口吗？　你：没有没有，都能吃。\n对方：要宝宝椅吗？　你：要的，麻烦给加一张。\n对方：贵姓？留个电话。　你：姓王，王先生，电话幺三八，幺二三四，五六七八。\n对方：六点半满了。　你：啊这样，那七点半以后呢？\n对方：你是机器人吧？　你：哈，被您听出来了，我是王先生的AI秘书。\n对方：好的，给您留好了。　你：好嘞，谢谢啊，周五见！",
                "听得到，您说。", "好嘞，不着急。", "我是{称呼}的秘书，替他打的。", "嗯，我看一下哈。", "嗯嗯，好的。", "好嘞，谢谢啊！", id = "xuezhang"),
        )
    }
}

/**
 * 一个场景模板:常打的那类电话写一份任务,拨号时套用、按实际改店名时间。
 * [scene] 是场景类型,取 [PhoneScript.SCENES] 里的键(「餐厅」「110」…「通用」),决定通话前准备哪份必问清单、用不用紧急口吻;
 * 拨号时它随任务一起带上(见 CallTaskBrief.scene),不再按任务文字里的关键词去猜。
 */
data class SceneTemplate(
    val id: String,
    val name: String,
    val scene: String,
    val task: String,
    /**
     * 可选的预存号码(手填或从通讯录选,存规整后的写法,见 CallPolicy.outgoingNumber);空 = 没存。
     * 套用模板时外拨页号码为空就填进去,已有别的号码时先问。预设模板都不带号码。
     */
    val number: String = "",
    /** 从通讯录选号码时那个联系人的显示名;手填号码时为空。只用来显示。 */
    val contact: String = "",
) {
    val emergency: Boolean get() = scene in PhoneScript.EMERGENCY
    val hasNumber: Boolean get() = number.isNotBlank()

    companion object {
        fun newId(): String = "t" + java.util.UUID.randomUUID().toString().replace("-", "").take(10)

        /** 默认 11 个 = 测试页 jevdemo 的场景预设(SC),只是示例:店名、时间、地址都可以改。id 固定,「恢复默认」按 id 认。 */
        val DEFAULTS = listOf(
            SceneTemplate("tpl_restaurant", "餐厅订位", "餐厅",
                "打给「外婆家（西湖文化广场店）」，订本周五晚上 6:30 的位置，三位（两个大人一个小孩），是结婚纪念日，最好靠窗。没位的话可以接受 7:30 以后。"),
            SceneTemplate("tpl_haircut", "理发预约", "理发",
                "打给「东田造型（湖滨店）」，约周六下午 2 点左右剪发，指定 Tony 老师，男士短发。没有的话周六下午其他时间也行。"),
            SceneTemplate("tpl_hotel", "酒店改期", "酒店",
                "打给「杭州西湖国宾馆」前台，把订单从 12 月 12 日入住 2 晚改成 12 月 19 日入住 2 晚。问清楚改期有没有费用，有费用先别改，说回头确认。"),
            SceneTemplate("tpl_parcel", "快递催件", "快递",
                "打给顺丰快递员（小王），问单号尾号 4821 的件今天能不能送到，送不到的话放楼下丰巢柜。"),
            SceneTemplate("tpl_clinic", "诊所问询", "诊所",
                "打给「瑞尔齿科（来福士店）」，问下周有没有洗牙的空位，问洗牙价格，只问不约。"),
            SceneTemplate("tpl_cancel", "退订会员", "退订",
                "打给某健身房前台，要求取消自动续费的月卡会员，问清楚本月是否已扣费、能否退。不同意任何挽留优惠。"),
            SceneTemplate("tpl_repair", "物业报修", "报修",
                "打给小区物业，报修 3 幢 2 单元 1102 厨房水槽下水管漏水，希望今天下午 4 点后上门。"),
            SceneTemplate("tpl_service", "4S 店保养", "保养",
                "打给「杭州宝马 4S 店（之江店）」售后，预约下周六上午做 2 万公里小保养，车型 3 系，问大概价格和时长。"),
            SceneTemplate("tpl_110", "报警 110", "110",
                "帮机主打 110 报警：机主家门口（杭州市拱墅区某小区 3 幢楼下）有人撬电动车，人还在现场，机主在楼上看着，不敢下去。"),
            SceneTemplate("tpl_120", "急救 120", "120",
                "帮机主打 120：机主父亲在家突然胸口疼、出冷汗，约 10 分钟前开始，人清醒能说话，68 岁，有高血压。地址按机主资料里的常用地址。"),
            SceneTemplate("tpl_119", "火警 119", "119",
                "帮机主打 119：机主所在小区 3 幢 11 楼邻居家厨房冒浓烟，有明火，楼道里有烟，机主已经带家人往楼下走。地址按机主资料里的常用地址。"),
        )
    }
}

/** 机主资料一项:[on] = 通话里可以用,关掉就当没有这条;[value] 空着也当没有。 */
data class OwnerItem(val key: String, val value: String, val on: Boolean) {
    /** 真会告诉模型的:打开了且填了内容。 */
    val effective: Boolean get() = on && value.isNotBlank()
}

/**
 * 通话人设、机主资料与场景模板。存在 files/call-persona.json(见 [CallPersonaSettings])。
 * 与测试页 jevdemo 一一对应:人设卡可多张、选一张在用;机主资料逐项开关,关掉的不发给模型。
 * 思考模型不在这里:电话沿用「语音 › 通话方式 › 想」里选的模型和备援链(见 [PersonaCalls.thinkModel]);
 * Jev 门限是内部常量 [PersonaCalls.JEV_THRESHOLD]。
 */
data class CallPersonaConfig(
    /** 按人设说话(人设卡、说话规则、自称秘书、紧急口吻、文字后处理)。 */
    val enabled: Boolean = false,
    /** 外拨有任务时:响铃时预生成开场/来意/分支/常驻问答并预合成,对方说话后 Jev 选播。 */
    val scripted: Boolean = true,
    /** 让模型加 Fish 语气标签([轻笑] 等);显示时去掉,朗读保留。只在朗读服务认这种标签时打开。 */
    val fishTags: Boolean = false,
    /**
     * 专注事情本身。对方那边嘈杂(旁人说话、电视、识别错的碎句)时,跟这通电话无关的话不接、不垫话;
     * 只回明显是对我方说、和这件事有关的话。默认开。
     */
    val focus: Boolean = true,
    val personas: List<PersonaCard> = PersonaCard.DEFAULTS,
    /** 在用那张卡的 [PersonaCard.id]。 */
    val activeId: String = PersonaCard.DEFAULTS[0].id,
    val owner: List<OwnerItem> = DEFAULT_OWNER,
    /** 场景模板,可以全删;旧文件里没有这一项时装默认 11 个。 */
    val templates: List<SceneTemplate> = SceneTemplate.DEFAULTS,
) {
    val card: PersonaCard get() = personas.firstOrNull { it.id == activeId } ?: personas.firstOrNull() ?: PersonaCard.DEFAULTS[0]
    val profile: String get() = PhoneScript.profileText(owner)

    /** 存盘前整理:至少一张卡、id 不空不重复、在用的那张存在;模板 id 不空不重复、场景类型认不出的当「通用」。 */
    fun normalized(): CallPersonaConfig {
        val seen = HashSet<String>()
        val list = personas.ifEmpty { PersonaCard.DEFAULTS }.map { p ->
            if (p.id.isBlank() || !seen.add(p.id)) p.copy(id = PersonaCard.newId()).also { seen.add(it.id) } else p
        }
        val seenT = HashSet<String>()
        val tpls = templates.map { t ->
            val fixed = if (PhoneScript.isScene(t.scene)) t else t.copy(scene = PhoneScript.SCENE_GENERAL)
            if (fixed.id.isBlank() || !seenT.add(fixed.id)) fixed.copy(id = SceneTemplate.newId()).also { seenT.add(it.id) } else fixed
        }
        return copy(personas = list, activeId = list.firstOrNull { it.id == activeId }?.id ?: list[0].id, templates = tpls)
    }

    companion object {
        /** 18 项预设,值全部留空由用户在「机主资料」里填;默认只勾称呼、手机、饮食忌口。 */
        val DEFAULT_OWNER = listOf(
            OwnerItem("称呼", "", true),
            OwnerItem("手机", "", true),
            OwnerItem("全名", "", false),
            OwnerItem("常用地址", "", false),
            OwnerItem("公司/单位", "", false),
            OwnerItem("邮箱", "", false),
            OwnerItem("生日", "", false),
            OwnerItem("车牌", "", false),
            OwnerItem("车型", "", false),
            OwnerItem("会员卡号", "", false),
            OwnerItem("快递收件人", "", false),
            OwnerItem("饮食忌口", "", true),
            OwnerItem("常去门店", "", false),
            OwnerItem("可约时间", "", false),
            OwnerItem("预算", "", false),
            OwnerItem("付款方式", "", false),
            OwnerItem("身份证后四位", "", false),
            OwnerItem("紧急联系人", "", false),
        )
    }
}

