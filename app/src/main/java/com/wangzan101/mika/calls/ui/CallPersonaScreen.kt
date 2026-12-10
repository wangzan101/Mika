package com.wangzan101.mika.calls.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import com.wangzan101.mika.R
import com.wangzan101.mika.calls.persona.CallPersonaConfig
import com.wangzan101.mika.calls.persona.CallPersonaSettings
import com.wangzan101.mika.calls.persona.OwnerItem
import com.wangzan101.mika.calls.persona.PersonaCard
import com.wangzan101.mika.ui.components.ActionSheet
import com.wangzan101.mika.ui.components.ButtonSize
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.GroupLabel
import com.wangzan101.mika.ui.components.InputRow
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.components.MikaButton
import com.wangzan101.mika.ui.components.MikaDialog
import com.wangzan101.mika.ui.components.MikaSwitch
import com.wangzan101.mika.ui.components.MikaTextField
import com.wangzan101.mika.ui.components.PageScaffold
import com.wangzan101.mika.ui.components.PillTone
import com.wangzan101.mika.ui.components.RowChevron
import com.wangzan101.mika.ui.components.RowValue
import com.wangzan101.mika.ui.components.SheetAction
import com.wangzan101.mika.ui.components.StatusPill
import com.wangzan101.mika.ui.components.keepsKeyboard
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.MikaType

/*
 * 通话人设与机主资料。照作者设置页的写法:电话设置里三个入口行(带摘要),点进各自的子页(场景模板见 CallSceneTemplateScreen);
 * 人设卡列表照「设置 › 人格 › 管理人格」(点一行弹操作面板,在用的带「在用」),编辑页改的是草稿、点「保存」才写下去;
 * 机主资料照「环境变量」的列表:每行名称 + 内容,行尾开关,点一行弹窗修改,末尾「添加一项」。
 * 思考模型和 Jev 门限不在这里设:电话沿用「语音 › 通话方式 › 想」的选择,门限是内部常量(见 PersonaCalls)。
 */

/** 被认真问是不是机器人/AI 时的固定说法,入口和人设页都写明。 */
private const val HONEST_NOTE = "被认真问是不是机器人/AI 时，会如实说是机主的 AI 秘书。"

/** 电话设置里「通话人设」一组:人设、机主资料、场景模板三个入口行。 */
@Composable
internal fun CallPersonaEntries(onPersona: () -> Unit, onOwner: () -> Unit, onTemplates: () -> Unit) {
    val cfg by CallPersonaSettings.get(LocalContext.current).state.collectAsState()
    GroupLabel("通话人设")
    GroupCard(note = HONEST_NOTE) {
        ListRow(MikaIcons.Person, "人设", first = true, onClick = onPersona, modifier = Modifier.testTag("call-settings-persona")) {
            if (cfg.enabled) RowValue("${clipText(cfg.card.shortName, 8)} · 已启用") else RowValue("已关闭")
            RowChevron()
        }
        ListRow(MikaIcons.Doc, "机主资料", onClick = onOwner, modifier = Modifier.testTag("call-settings-owner")) {
            RowValue(ownerSummary(cfg))
            RowChevron()
        }
        ListRow(MikaIcons.ListChecks, "场景模板", onClick = onTemplates, modifier = Modifier.testTag("call-settings-templates")) {
            RowValue(if (cfg.templates.isEmpty()) "无" else "${cfg.templates.size} 个")
            RowChevron()
        }
    }
}

/** 「已填 8 · 勾选 3」:填了内容的项数、打开且填了的项数(只有后者会告诉对方)。 */
private fun ownerSummary(cfg: CallPersonaConfig): String {
    val filled = cfg.owner.count { it.value.isNotBlank() }
    val on = cfg.owner.count { it.effective }
    return if (filled == 0) "未填" else "已填 $filled · 勾选 $on"
}

// ---------------------------------------------------------------- 人设

/** 人设页:总开关、人设卡列表(选一张在用)、说话方式两个开关。点卡片弹操作面板,「编辑」进编辑页。 */
@Composable
fun CallPersonaScreen(onBack: () -> Unit) {
    val settings = CallPersonaSettings.get(LocalContext.current)
    // 正在编辑的卡片 id;NEW_CARD 是新建(保存时才真的加进列表)
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    val open = editing
    if (open != null) {
        val cfg by settings.state.collectAsState()
        val card = cfg.personas.firstOrNull { it.id == open }
        val blank = remember(open) { PersonaCard("", "", id = PersonaCard.newId()) }
        PersonaCardEditor(
            card = card ?: blank,
            isNew = card == null,
            onSave = { settings.saveCard(it); editing = null },
            onBack = { editing = null },
        )
        return
    }
    BackHandler(onBack = onBack)
    PersonaList(settings, onBack, onEdit = { editing = it })
}

private const val NEW_CARD = "\u0000new"

@Composable
private fun PersonaList(settings: CallPersonaSettings, onBack: () -> Unit, onEdit: (String) -> Unit) {
    val cfg by settings.state.collectAsState()
    var acting by remember { mutableStateOf<PersonaCard?>(null) }
    var deleting by remember { mutableStateOf<PersonaCard?>(null) }
    val voiceModeName = stringResource(R.string.voice_hub_call_mode)
    val thinkName = stringResource(R.string.call_mode_think)

    PageScaffold("通话人设", onBack) {
        GroupCard(note = "关掉后电话按 Mika 原来的说话方式，不用人设卡和机主资料。") {
            ListRow(
                MikaIcons.Person, "按人设说话", first = true,
                modifier = Modifier.toggleable(cfg.enabled, role = Role.Switch) { v -> settings.update { it.copy(enabled = v) } }
                    .testTag("call-persona-enabled"),
            ) { MikaSwitch(cfg.enabled, null) }
        }

        GroupLabel("人设卡")
        GroupCard(note = "点一张可以用它、编辑、复制或删除。$HONEST_NOTE") {
            cfg.personas.forEachIndexed { i, p ->
                ListRow(
                    null, p.name.ifBlank { "未命名" }, subtitle = oneLine(p.who.replace(Regex("【[^】]*】"), "")).ifEmpty { null },
                    first = i == 0, titleMaxLines = 1, onClick = { acting = p }, modifier = Modifier.testTag("call-persona-card"),
                ) { if (p.id == cfg.card.id) StatusPill(stringResource(R.string.persona_in_use), PillTone.Accent) }
            }
            ListRow(MikaIcons.Plus, "新建人设", onClick = { onEdit(NEW_CARD) }, modifier = Modifier.testTag("call-persona-new"))
        }

        GroupLabel("说话方式")
        GroupCard(note = "思考用「$voiceModeName › $thinkName」里选的模型和备援，紧急电话会想得更细。") {
            ListRow(
                MikaIcons.Route, "预合成 + Jev 选播", first = true,
                note = "外拨有任务时，响铃期间先写好开场、来意和几种应对并合成好；对方说话后由 Jev 选一句直接播，选不准再现想。Jev 用「设置 › Jev」里配的那个。",
                modifier = Modifier.toggleable(cfg.scripted, enabled = cfg.enabled, role = Role.Switch) { v -> settings.update { it.copy(scripted = v) } },
            ) { MikaSwitch(cfg.scripted, null, enabled = cfg.enabled) }
            ListRow(
                MikaIcons.Sound, "Fish 语气标签",
                note = "让回复偶尔带 [轻笑] 这类语气提示，朗读时用上、屏幕上不显示。只在朗读用 Fish 时打开。",
                modifier = Modifier.toggleable(cfg.fishTags, enabled = cfg.enabled, role = Role.Switch) { v -> settings.update { it.copy(fishTags = v) } },
            ) { MikaSwitch(cfg.fishTags, null, enabled = cfg.enabled) }
            ListRow(
                MikaIcons.Route, "专注事情本身",
                note = "对方那边吵（旁人说话、电视、听错的碎句）时，跟这件事无关的话不接、不垫话；对方问问题或喊“喂”照常回。",
                modifier = Modifier.toggleable(cfg.focus, enabled = cfg.enabled, role = Role.Switch) { v -> settings.update { it.copy(focus = v) } }
                    .testTag("call-persona-focus"),
            ) { MikaSwitch(cfg.focus, null, enabled = cfg.enabled) }
        }
    }

    acting?.let { p ->
        ActionSheet(
            p.name.ifBlank { "未命名" },
            listOfNotNull(
                if (p.id != cfg.card.id) SheetAction("用这一张") { settings.setActive(p.id) } else null,
                SheetAction("编辑") { onEdit(p.id) },
                SheetAction(stringResource(R.string.persona_copy)) { settings.duplicateCard(p.id) },
                if (cfg.personas.size > 1) SheetAction(stringResource(R.string.confirm_delete), destructive = true) { deleting = p } else null,
            ),
            onDismiss = { acting = null },
        )
    }

    deleting?.let { p ->
        MikaDialog(
            onDismissRequest = { deleting = null },
            title = { Text("删除「${p.name.ifBlank { "未命名" }}」？") },
            text = { Text(if (p.id == cfg.card.id) "这张正在用，删掉后改用列表里的第一张。" else "删掉后找不回来。") },
            confirmButton = {
                TextButton({ settings.deleteCard(p.id); deleting = null }, Modifier.testTag("call-persona-delete-confirm")) {
                    Text(stringResource(R.string.confirm_delete), color = MikaTheme.colors.bad)
                }
            },
            dismissButton = { TextButton({ deleting = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

/** 编辑一张人设卡:改的是草稿,点「保存」才写下去;有没保存的改动就离开会先问一句。 */
@Composable
private fun PersonaCardEditor(card: PersonaCard, isNew: Boolean, onSave: (PersonaCard) -> Unit, onBack: () -> Unit) {
    var draft by remember(card.id) { mutableStateOf(card) }
    var leaving by remember { mutableStateOf(false) }
    val dirty = draft != card
    val canSave = draft.name.isNotBlank() && (dirty || isNew)
    fun leave() { if (dirty) leaving = true else onBack() }
    BackHandler { leave() }

    PageScaffold(if (isNew) "新建人设" else "编辑人设", onBack = { leave() }) {
        GroupCard {
            InputRow("名字", draft.name, { v -> draft = draft.copy(name = v.replace('\n', ' ')) }, "比如：学姐（温柔亲切）",
                first = true, modifier = Modifier.testTag("call-persona-name"))
        }

        GroupLabel("人设")
        GroupCard(note = "年龄、性格、口头禅、说话节奏。自称统一是「机主资料」里称呼的秘书,写成 {称呼} 会自动替换。") {
            TextArea(draft.who, "比如：二十三四岁的女生，说话带笑，事情说得清清楚楚…", "call-persona-who") { v -> draft = draft.copy(who = v) }
        }

        GroupLabel("说话样本")
        GroupCard(note = "一行一轮，写成「对方：…　你：…」。只学语气和用词，内容按每次任务来。") {
            TextArea(draft.examples, "对方：喂，哪位？　你：您好呀，想跟您订个位子～", "call-persona-examples") { v -> draft = draft.copy(examples = v) }
        }

        GroupLabel("常用句")
        GroupCard(note = "遇到这几种情况直接播这句，不等模型现想。垫话和应声空着时用默认的。") {
            InputRow("听得到吗", draft.hear, { v -> draft = draft.copy(hear = v) }, "对方问听不听得到", first = true)
            InputRow("让稍等", draft.wait, { v -> draft = draft.copy(wait = v) }, "对方让稍等")
            InputRow("你是谁", draft.whoami, { v -> draft = draft.copy(whoami = v) }, "对方问是谁打来的")
            InputRow("问句垫话", draft.fillQ, { v -> draft = draft.copy(fillQ = v) }, PersonaCard.DEFAULTS[0].fillQ)
            InputRow("陈述垫话", draft.fillS, { v -> draft = draft.copy(fillS = v) }, PersonaCard.DEFAULTS[0].fillS)
            InputRow("先应一声", draft.ack, { v -> draft = draft.copy(ack = v) }, PersonaCard.DEFAULTS[0].ack)
        }

        MikaButton(
            stringResource(R.string.save),
            { onSave(draft.copy(name = draft.name.trim())) },
            size = ButtonSize.Medium, enabled = canSave,
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 12.dp).testTag("call-persona-save"),
        )
    }

    if (leaving) {
        MikaDialog(
            onDismissRequest = { leaving = false },
            title = { Text("放弃这次修改？") },
            text = { Text("改的内容还没保存。") },
            confirmButton = {
                TextButton({ leaving = false; onBack() }) { Text("放弃", color = MikaTheme.colors.bad) }
            },
            dismissButton = { TextButton({ leaving = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

/** 卡片本身就是输入框的外形(同「设置 › 人格」的指令框):里面是不带描边的多行输入区。 */
@Composable
internal fun TextArea(value: String, hint: String, tag: String, onChange: (String) -> Unit) {
    val c = MikaTheme.colors
    Box(Modifier.fillMaxWidth().heightIn(min = 96.dp).padding(horizontal = 16.dp, vertical = 14.dp)) {
        if (value.isEmpty()) Text(hint, style = MikaType.Body, color = c.ink3)
        BasicTextField(
            value, onChange,
            modifier = Modifier.fillMaxWidth().heightIn(min = 68.dp).keepsKeyboard().testTag(tag),
            textStyle = MikaType.Body.copy(color = c.ink, textDirection = TextDirection.Content),
            cursorBrush = SolidColor(c.accent),
        )
    }
}

// ---------------------------------------------------------------- 机主资料

/** 机主资料页:每行名称 + 内容,行尾开关(打开才会在通话里用);点一行弹窗修改或删除,末尾「添加一项」。 */
@Composable
fun CallOwnerScreen(onBack: () -> Unit) {
    val settings = CallPersonaSettings.get(LocalContext.current)
    val cfg by settings.state.collectAsState()
    // 正在改第几项;-1 是新加一项
    var editing by remember { mutableStateOf<Int?>(null) }
    BackHandler(onBack = onBack)

    PageScaffold("机主资料", onBack) {
        GroupCard(note = "打开的才会在通话里用到，关掉或空着就当没有这条。「手机」打开且填了号码，对方要电话就报这个号；否则说留这个来电号码。") {
            cfg.owner.forEachIndexed { i, item ->
                ListRow(
                    null, item.key.ifBlank { "未命名" }, subtitle = item.value.ifBlank { "未填" }.let { clipText(it, 40) },
                    first = i == 0, titleMaxLines = 1, onClick = { editing = i }, modifier = Modifier.testTag("call-owner-row"),
                ) {
                    MikaSwitch(item.on, { v -> settings.saveOwner(i, item.copy(on = v)) })
                }
            }
            ListRow(MikaIcons.Plus, "添加一项", first = cfg.owner.isEmpty(), onClick = { editing = -1 },
                modifier = Modifier.testTag("call-owner-add"))
        }
    }

    editing?.let { i ->
        val item = cfg.owner.getOrNull(i)
        OwnerItemDialog(
            item = item,
            onSave = { settings.saveOwner(i.takeIf { item != null }, it); editing = null },
            onDelete = if (item != null) ({ settings.deleteOwner(i); editing = null }) else null,
            onDismiss = { editing = null },
        )
    }
}

/** 改/加一项机主资料:名称、内容两个输入框;改已有的一项时下面多一个「删除这一项」。 */
@Composable
private fun OwnerItemDialog(item: OwnerItem?, onSave: (OwnerItem) -> Unit, onDelete: (() -> Unit)?, onDismiss: () -> Unit) {
    var key by remember { mutableStateOf(item?.key.orEmpty()) }
    var value by remember { mutableStateOf(item?.value.orEmpty()) }
    MikaDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (item == null) "添加一项" else key.ifBlank { "修改" }) },
        text = {
            Column {
                MikaTextField(
                    key, { key = it.replace('\n', ' ') }, singleLine = true,
                    label = { Text("名称") }, placeholder = { Text("比如：会员卡号") },
                    modifier = Modifier.fillMaxWidth().testTag("call-owner-key"),
                )
                MikaTextField(
                    value, { value = it }, maxLines = 4,
                    label = { Text("内容") }, placeholder = { Text("未填") },
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp).testTag("call-owner-value"),
                )
                if (onDelete != null) {
                    TextButton(onDelete, Modifier.padding(top = 4.dp).testTag("call-owner-delete")) {
                        Text("删除这一项", color = MikaTheme.colors.bad)
                    }
                }
            }
        },
        confirmButton = {
            TextButton({ onSave(OwnerItem(key.trim(), value.trim(), item?.on ?: true)) }, enabled = key.isNotBlank(),
                modifier = Modifier.testTag("call-owner-save")) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** 列表里只露一行:压成一行,太长截断加省略号。 */
internal fun oneLine(text: String): String = clipText(text.replace(Regex("\\s+"), " ").trim(), 40)

internal fun clipText(text: String, max: Int): String {
    if (text.codePointCount(0, text.length) <= max) return text
    return text.substring(0, text.offsetByCodePoints(0, max)) + "…"
}
